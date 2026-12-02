import Stripe from "stripe";
import request from "supertest";
import { afterEach, expect, it, vi } from "vitest";
import { createApp } from "../src/app.js";
import { Banking } from "../src/core/banking.js";
import { Evidence } from "../src/modules/ekyc/ekyc.service.js";
import { Payments } from "../src/modules/payments/payment.service.js";
import { StripeGateway } from "../src/modules/payments/stripe.provider.js";
import { FaceService } from "../src/modules/security/face.js";
import { Fault } from "../src/shared/errors.js";
import { MemoryStore } from "./support/memory-store.js";
async function fixture(externalTransfer = false, loanMode?: "FULL_ID" | "DEMO_SELFIE_ONLY",
  now = Date.now, legacyPending = false) {
  const s = new MemoryStore();
  await s.run(async (t) => {
    t.set("users/alice", { role: "CUSTOMER", active: true });
    t.set("customers/alice", { uidRef: "alice", fullName: "Alice",
      ...(loanMode && { kycStatus: "VERIFIED" }) });
    if (loanMode) {
      t.set("ekycCustomerHeads/alice", { requestId: "verified" });
      t.set("ekycRequests/verified", { customerUid: "alice", reviewStatus: "VERIFIED", mode: loanMode });
    }
    if (legacyPending) {
      t.set("loanApplications/legacy", { id: "legacy", customerUid: "alice", status: "PENDING" });
    }
    t.set("users/officer", { role: "OFFICER", active: true });
    t.set("officers/officer", { active: true, permissions: ["CUSTOMER_ADMIN", "RATE_UPDATE"] });
    t.set("users/restricted", { role: "OFFICER", active: true });
    t.set("officers/restricted", { active: true, permissions: ["AUDIT_READ"] });
    t.set("savingsDetails/sav-account", { productId: "sav-standard" });
    t.set("bankBranches/central", {
      active: true,
      name: "Central",
      latitude: 10.78,
      longitude: 106.7,
    });
    t.set("bankBranches/west", {
      active: true,
      name: "West",
      latitude: 10.77,
      longitude: 106.68,
    });
    t.set("accounts/a", {
      ownerUid: "alice",
      availableMinor: 100,
      bookedMinor: 100,
      currency: "VND",
      status: "ACTIVE",
      ...(externalTransfer ? { type: "CHECKING", demo: true } : {}),
    });
    t.set("accounts/b", {
      ownerUid: "bob",
      availableMinor: 0,
      bookedMinor: 0,
      currency: "VND",
      status: "ACTIVE",
      version: 0,
    });
  });
  const face = loanMode && new FaceService("https://example.test", Buffer.alloc(32), .5, .1, 1000);
  if (face) {
    vi.spyOn(face, "activeTemplate").mockImplementation(async (_t, uid) => ({
      uid, enrollmentId: "face-enrollment", requestId: "verified", status: "VERIFIED",
      model: "buffalo_l", version: "test", createdAt: 0, expiresAt: Number.MAX_SAFE_INTEGER, encrypted: "",
    }));
    vi.spyOn(face, "matchOwner").mockImplementation(async (_template, _mime, bytes) => {
      if (bytes.toString() !== "matched") throw new Fault("FACE_MISMATCH", 403);
    });
  }
  const b = new Banking(s, { otpSecret: "test", deliver: async () => {}, face, now });
  return createApp({
    bank: b,
    evidence: new Evidence(b, undefined),
    s3: loanMode ? {
      upload: async () => ({ url: "https://example.test/upload", fields: {} }),
      verify: async () => "verified-photo-version",
      download: async (photo) => "https://example.test/" + photo.versionId,
    } : undefined,
    payments: new Payments(b, undefined),
    authenticate: async (token) => {
      if (token === "officer")
        return { uid: "officer", role: "OFFICER", permissions: ["CUSTOMER_ADMIN", "RATE_UPDATE"] };
      if (token === "restricted")
        return { uid: "restricted", role: "OFFICER", permissions: ["AUDIT_READ"] };
      if (token !== "valid") throw Error("bad token");
      return { uid: "alice", role: "CUSTOMER", permissions: [] };
    },
  });
}

afterEach(() => {
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
});

it("requires full identity verification before accepting loan collateral", async () => {
  const app = await fixture(true);
  await request(app).get("/loans/eligibility").set("Authorization", "Bearer valid")
    .expect(200).expect(({ body }) => expect(body.verified).toBe(false));
  await request(app).post("/loans/applications").set("Authorization", "Bearer valid")
    .send({ amountMinor: 50_000_000, termMonths: 24, paymentFrequency: "MONTHLY",
      purpose: "Mua nhà", requestId: "loan", collateral: "Nhà ở", photoIds: ["photo"] })
    .expect(409).expect(({ body }) => expect(body.error).toBe("LOAN_EKYC_REQUIRED"));
  const selfie = await fixture(true, "DEMO_SELFIE_ONLY");
  await request(selfie).get("/loans/eligibility").set("Authorization", "Bearer valid")
    .expect(200).expect(({ body }) => expect(body.verified).toBe(false));
  await request(selfie).post("/loans/loan/face").set("Authorization", "Bearer valid")
    .set("Content-Type", "image/jpeg").send(Buffer.from("matched"))
    .expect(409).expect(({ body }) => expect(body.error).toBe("LOAN_EKYC_REQUIRED"));
});

it("requires a recent face match for the same loan before accepting uploads or submission", async () => {
  let now = 1000;
  const app = await fixture(true, "FULL_ID", () => now);
  const sendFace = (requestId: string, image: string) => request(app).post(`/loans/${requestId}/face`)
    .set("Authorization", "Bearer valid").set("Content-Type", "image/jpeg").send(Buffer.from(image));
  const upload = (requestId: string) => request(app).post("/loans/collateral/uploads")
    .set("Authorization", "Bearer valid").send({ requestId, mime: "image/jpeg", bytes: 123 });
  const submit = (photoId: string) => request(app).post("/loans/applications")
    .set("Authorization", "Bearer valid").send({
      amountMinor: 50_000_000, termMonths: 24, paymentFrequency: "MONTHLY", purpose: "Renovation",
      requestId: "loan", collateral: "House", photoIds: [photoId],
    });
  const requireFace = ({ body }: { body: { error: string } }) => expect(body.error).toBe("LOAN_FACE_REQUIRED");
  await upload("loan").expect(409).expect(requireFace);
  await sendFace("loan", "mismatched").expect(403);
  await upload("loan").expect(409).expect(requireFace);
  const proof = await sendFace("loan", "matched").expect(200);
  await upload("another-loan").expect(409).expect(requireFace);
  const ticket = await upload("loan").expect(200);
  now = proof.body.expiresAt;
  await submit(ticket.body.id).expect(409).expect(requireFace);
  await sendFace("loan", "matched").expect(200);
  await submit(ticket.body.id).expect(200);
});

it("binds verified collateral to one loan and restricts photo access to reviewers", async () => {
  const app = await fixture(true, "FULL_ID");
  const create = (payload: object) => request(app).post("/loans/applications")
    .set("Authorization", "Bearer valid").send(payload);
  const loan = { amountMinor: 50_000_000, termMonths: 24, paymentFrequency: "MONTHLY",
    purpose: "Mua nhà", requestId: "loan", collateral: "Nhà ở" };
  await create({ ...loan, photoIds: [] }).expect(400);
  for (const requestId of [loan.requestId, "another-loan"]) {
    await request(app).post(`/loans/${requestId}/face`).set("Authorization", "Bearer valid")
      .set("Content-Type", "image/jpeg").send(Buffer.from("matched")).expect(200);
  }
  const ticket = await request(app).post("/loans/collateral/uploads")
    .set("Authorization", "Bearer valid")
    .send({ requestId: loan.requestId, mime: "image/jpeg", bytes: 123 }).expect(200);
  const photoIds = [ticket.body.id];
  await create({ ...loan, requestId: "another-loan", photoIds }).expect(409);
  const application = await create({ ...loan, photoIds }).expect(200);
  expect(application.body).toMatchObject({ status: "PENDING", collateral: "Nhà ở", photoIds });
  await create({ ...loan, photoIds }).expect(200)
    .expect(({ body }) => expect(body.id).toBe(application.body.id));
  const photo = "/officer/loans/" + application.body.id + "/collateral/0";
  await request(app).get(photo).set("Authorization", "Bearer valid").expect(403);
  await request(app).get(photo).set("Authorization", "Bearer restricted").expect(403);
  await request(app).get(photo).set("Authorization", "Bearer officer").expect(200)
    .expect(({ body }) => expect(body.url).toBe("https://example.test/verified-photo-version"));
});

it("allows one pending loan per customer and accepts a new application after review", async () => {
  const app = await fixture(true, "FULL_ID");
  const auth = { Authorization: "Bearer valid" };
  const face = (requestId: string) => request(app).post(`/loans/${requestId}/face`).set(auth)
    .set("Content-Type", "image/jpeg").send(Buffer.from("matched"));
  const upload = (requestId: string) => request(app).post("/loans/collateral/uploads").set(auth)
    .send({ requestId, mime: "image/jpeg", bytes: 123 });
  const pending = () => request(app).get("/loans/applications/pending").set(auth);
  const loan = async (requestId: string) => {
    await face(requestId).expect(200);
    const ticket = await upload(requestId).expect(200);
    return {
      requestId, amountMinor: 50_000_000, termMonths: 24, paymentFrequency: "MONTHLY",
      purpose: "Renovation", collateral: "House", photoIds: [ticket.body.id],
    };
  };
  const submit = (payload: Awaited<ReturnType<typeof loan>>) =>
    request(app).post("/loans/applications").set(auth).send(payload);
  const payloads = [await loan("loan-one"), await loan("loan-two")];
  const responses = await Promise.all(payloads.map(submit));
  expect(responses.map(({ status }) => status).sort()).toEqual([200, 409]);
  const winner = responses.findIndex(({ status }) => status === 200);
  const appId = responses[winner].body.id;
  expect(responses[1 - winner].body.error).toBe("LOAN_PENDING_EXISTS");
  await pending().expect(200).expect(({ body }) => expect(body.application.id).toBe(appId));
  await request(app).get("/loans/eligibility").set(auth).expect(409)
    .expect(({ body }) => expect(body.error).toBe("LOAN_PENDING_EXISTS"));
  await submit(payloads[winner]).expect(200).expect(({ body }) => expect(body.id).toBe(appId));
  await face("loan-three").expect(409).expect(({ body }) => expect(body.error).toBe("LOAN_PENDING_EXISTS"));
  await upload(payloads[1 - winner].requestId).expect(409)
    .expect(({ body }) => expect(body.error).toBe("LOAN_PENDING_EXISTS"));
  await request(app).post(`/officer/loans/${appId}/review`).set("Authorization", "Bearer officer")
    .send({ decision: "APPROVED" }).expect(200);
  await pending().expect(200).expect({ application: null });
  await submit(payloads[1 - winner]).expect(200);
});

it("recognizes a pending application created before the per-customer record", async () => {
  const app = await fixture(true, "FULL_ID", Date.now, true);
  await request(app).get("/loans/applications/pending").set("Authorization", "Bearer valid")
    .expect(200).expect(({ body }) => expect(body.application.id).toBe("legacy"));
  await request(app).get("/loans/eligibility").set("Authorization", "Bearer valid")
    .expect(409).expect(({ body }) => expect(body.error).toBe("LOAN_PENDING_EXISTS"));
  await request(app).post("/officer/loans/legacy/review").set("Authorization", "Bearer officer")
    .send({ decision: "REJECTED" }).expect(200);
  await request(app).get("/loans/applications/pending").set("Authorization", "Bearer valid")
    .expect(200).expect({ application: null });
});

it("requires an authenticated owned eKYC draft before forwarding the CCCD image", async () => {
  const app = await fixture();
  vi.stubEnv("FPT_AI_KEY", "test-key");
  const fetchMock = vi.fn(async () => Response.json({ errorCode: 0, data: [{ type: "new", id: "123456789012", name: "Test User", dob: "01/01/2000" }] }));
  vi.stubGlobal("fetch", fetchMock);
  const draft = await request(app).post("/ekyc").set("Authorization", "Bearer valid").send({ consented: true }).expect(200);
  await request(app).post(`/ekyc/${draft.body.id}/recognize`).set("Content-Type", "image/jpeg").send(Buffer.from("image")).expect(401);
  await request(app).post("/ekyc/unknown/recognize").set("Authorization", "Bearer valid").set("Content-Type", "image/jpeg").send(Buffer.from("image")).expect(404);
  expect(fetchMock).not.toHaveBeenCalled();
  const response = await request(app).post(`/ekyc/${draft.body.id}/recognize`).set("Authorization", "Bearer valid").set("Content-Type", "image/jpeg").send(Buffer.from("image")).expect(200);
  expect(response.body).toMatchObject({ nationalIdNumber: "123456789012", dateOfBirth: "2000-01-01" });
  expect(fetchMock).toHaveBeenCalledTimes(1);
});

it("accepts a supported destination bank on external transfers and rejects unknown banks", async () => {
  const app = await fixture(true);
  const body = { requestId: "external-bank", accountId: "a", amountMinor: 25,
    currency: "VND", bankCode: "BIDV", beneficiaryAccount: "0000000001" };
  await request(app).post("/external-transfers").set("Authorization", "Bearer valid")
    .send(body).expect(200).expect(({ body: result }) => expect(result).toMatchObject({
      bankCode: "BIDV", beneficiaryAccount: "0000000001", status: "CREATED",
    }));
  await request(app).post("/external-transfers").set("Authorization", "Bearer valid")
    .send({ ...body, requestId: "unknown-bank", bankCode: "UNKNOWN" }).expect(400);
});

it("returns a walking route to the branch selected on the map", async () => {
  vi.stubEnv("OPENROUTESERVICE_API_KEY", "");
  vi.stubEnv("GOOGLE_ROUTES_API_KEY", "test-key");
  vi.stubGlobal("fetch", async (url: string, options: RequestInit) => {
    const body = JSON.parse(String(options.body));
    if (
      url !== "https://routes.googleapis.com/directions/v2:computeRoutes" ||
      body.travelMode !== "WALK" ||
      body.destination?.location?.latLng?.longitude !== 106.68
    ) {
      return new Response(null, { status: 400 });
    }
    return Response.json({
      routes: [
        {
          distanceMeters: 420,
          duration: "330s",
          polyline: { encodedPolyline: "_p~iF~ps|U_ulLnnqC" },
        },
      ],
    });
  });

  const response = await request(await fixture())
    .post("/branches/routes")
    .set("Authorization", "Bearer valid")
    .send({ latitude: 10.7769, longitude: 106.7009, branchId: "west" });

  expect(response.status).toBe(200);
  expect(response.body).toMatchObject({
    branch: { id: "west" },
    distanceMeters: 420,
    duration: "330s",
    encodedPolyline: "_p~iF~ps|U_ulLnnqC",
  });
});

it("selects the shortest walking route even when another branch is closer geographically", async () => {
  vi.stubEnv("OPENROUTESERVICE_API_KEY", "");
  vi.stubEnv("GOOGLE_ROUTES_API_KEY", "test-key");
  vi.stubGlobal("fetch", async (url: string, options: RequestInit) => {
    if (url.endsWith(":computeRouteMatrix"))
      return new Response(null, { status: 400 });
    const body = JSON.parse(String(options.body));
    return Response.json({
      routes: [
        {
          distanceMeters: body.destination.location.latLng.longitude === 106.7 ? 500 : 410,
          duration: "390s",
          polyline: { encodedPolyline: "_p~iF~ps|U_ulLnnqC" },
        },
      ],
    });
  });

  const response = await request(await fixture())
    .post("/branches/routes")
    .set("Authorization", "Bearer valid")
    .send({ latitude: 10.7769, longitude: 106.7009 });

  expect(response.status).toBe(200);
  expect(response.body.branch.id).toBe("west");
  expect(response.body.selection).toBe("SHORTEST_WALKING_DISTANCE");
});
it("uses openrouteservice walking distances to select and return a route", async () => {
  vi.stubEnv("OPENROUTESERVICE_API_KEY", "ors-test-key");
  vi.stubGlobal("fetch", async (url: string, options: RequestInit) => {
    expect(url).toBe("https://api.heigit.org/openrouteservice/v2/directions/foot-walking/json");
    expect((options.headers as Record<string, string>).Authorization).toBe("ors-test-key");
    const body = JSON.parse(String(options.body));
    expect(body.coordinates[0]).toEqual([106.7009, 10.7769]);
    expect(body.preference).toBe("shortest");
    return Response.json({ routes: [{ summary: { distance: body.coordinates[1][0] === 106.68 ? 410 : 500, duration: 390 }, geometry: "_p~iF~ps|U_ulLnnqC" }] });
  });
  const response = await request(await fixture()).post("/branches/routes")
    .set("Authorization", "Bearer valid").send({ latitude: 10.7769, longitude: 106.7009 });
  expect(response.status).toBe(200);
  expect(response.body).toMatchObject({ branch: { id: "west" }, distanceMeters: 410, duration: "390s", selection: "SHORTEST_WALKING_DISTANCE" });
});
it("health is public but accounts require a verified token", async () => {
  const app = await fixture();
  expect((await request(app).get("/health")).status).toBe(200);
  expect((await request(app).get("/accounts")).status).toBe(401);
  expect(
    (await request(app).get("/accounts").set("Authorization", "Bearer fake"))
      .status,
  ).toBe(401);
  expect(
    (
      await request(app)
        .get("/accounts")
        .set("Authorization", "Bearer valid")
    ).body.items,
  ).toHaveLength(1);
});
it("restricts rate policy catalog and listing to RATE_UPDATE officers and records reasons", async () => {
  const app = await fixture();
  await request(app).get("/officer/rate-types").set("Authorization", "Bearer valid").expect(403);
  await request(app).get("/officer/rate-types").set("Authorization", "Bearer officer").expect(200).expect(({ body }) => expect(body).toEqual([
    { rateType: "SAVINGS", name: "Lãi suất tiết kiệm" },
    { rateType: "LOAN", name: "Lãi vay" },
  ]));
  const payload = { rateType: "SAVINGS", annualRateBasisPoints: 650, effectiveFrom: Date.now() + 60_000, reason: "Điều chỉnh theo chính sách kỳ hạn" };
  const created = await request(app).post("/officer/rate-policies").set("Authorization", "Bearer officer").send(payload).expect(200);
  expect(created.body.version).toBe(1);
  await request(app).get("/officer/rate-policies").set("Authorization", "Bearer officer").expect(200).expect(({ body }) => expect(body.items[0]).toMatchObject({ ...payload, createdBy: "officer", rateType: "SAVINGS", status: "SCHEDULED" }));
  await request(app).post("/officer/rate-policies").set("Authorization", "Bearer officer").send({ ...payload, rateType: "UNKNOWN" }).expect(400);
  await request(app).post("/officer/rate-policies").set("Authorization", "Bearer officer").send({ ...payload, reason: " " }).expect(400);
  await request(app).get("/officer/rate-policies").set("Authorization", "Bearer restricted").expect(403);
  await request(app).post("/officer/rate-policies").set("Authorization", "Bearer restricted").send(payload).expect(403);
});
it("accepts template transfer input and returns canonical intentId", async () => {
  const app = await fixture();
  const r = await request(app)
    .post("/transfers/intents")
    .set("Authorization", "Bearer valid")
    .send({
      requestId: "canonical-transfer",
      sourceId: "a",
      target: { kind: "ACCOUNT", id: "b" },
      amountMinor: 10,
      currency: "VND",
    });
  expect(r.status).toBe(200);
  expect(r.body.intentId).toBe(r.body.id);
});
it("requires an authorized officer to update a customer through the unversioned PATCH route", async () => {
  const app = await fixture();
  const path = "/officer/customers/alice";
  const update = { fullName: "Alice Nguyen", reason: "Corrected legal name" };
  await request(app).patch(path).set("Authorization", "Bearer valid").send(update).expect(403);
  await request(app).patch("/v1" + path).set("Authorization", "Bearer officer").send(update).expect(404);
  await request(app).patch(path).set("Authorization", "Bearer officer").send(update).expect(200);
  const profile = await request(app).get("/me").set("Authorization", "Bearer valid").expect(200);
  expect(profile.body.fullName).toBe(update.fullName);
});
it("mounts the unversioned eKYC routes and reports missing S3 configuration", async () => {
  const app = await fixture();
  const draft = await request(app)
    .post("/ekyc")
    .set("Authorization", "Bearer valid")
    .send({ consented: true })
    .expect(200);
  const id = draft.body.id;
  expect(id).toEqual(expect.any(String));
  const own = await request(app)
    .get("/ekyc?limit=1")
    .set("Authorization", "Bearer valid")
    .expect(200);
  expect(own.body.items).toEqual([expect.objectContaining({ id, reviewStatus: "DRAFT" })]);
  expect(own.body.submissionStatus).toBe("STORAGE_SETUP_REQUIRED");
  const ticket = await request(app)
    .post(`/ekyc/${id}/uploads`)
    .set("Authorization", "Bearer valid")
    .send({ mime: "image/jpeg", bytes: 1000, index: 0 })
    .expect(503);
  expect(ticket.body.error).toBe("SETUP_REQUIRED");
  await request(app).get("/officer/ekyc").set("Authorization", "Bearer officer").expect(403);
});
it("rejects privileged profile fields", async () => {
  const app = await fixture();
  expect(
    (
      await request(app)
        .patch("/me")
        .set("Authorization", "Bearer valid")
        .send({ role: "OFFICER" })
    ).status,
  ).toBe(400);
});
it("reports unconfigured chatbot and missing providers", async () => {
  const app = await fixture();
  const r = await request(app)
    .get("/capabilities")
    .set("Authorization", "Bearer valid");
  expect(r.body.chatbot).toBe("SETUP_REQUIRED");
  expect(r.body.s3).toBe("SETUP_REQUIRED");
  expect(r.body.stripe).toBe("SETUP_REQUIRED");
});
it("rejects forged Stripe events at the HTTP boundary", async () => {
  const app = await fixture();
  const r = await request(app)
    .post("/webhooks/stripe")
    .send({ type: "payment_intent.succeeded" });
  expect(r.status).toBe(503);
});
it("rejects malformed JSON with safe errors", async () => {
  const app = await fixture();
  const r = await request(app)
    .patch("/me")
    .set("Authorization", "Bearer valid")
    .set("Content-Type", "application/json")
    .send("{invalid");
  expect(r.status).toBe(400);
  expect(r.body.error).toBeDefined();
  expect(JSON.stringify(r.body)).not.toContain("SyntaxError");
});
it("configured webhook rejects a forged signature without processing data", async () => {
  const bank = new Banking(new MemoryStore(), {
      otpSecret: "test",
      deliver: async () => {},
    }),
    payments = new Payments(
      bank,
      new StripeGateway(new Stripe("sk_test_dummy"), "whsec_dummy"),
    );
  const app = createApp({
    bank,
    payments,
    evidence: new Evidence(bank, undefined),
    authenticate: async () => {
      throw Error("unused");
    },
  });
  const r = await request(app)
    .post("/webhooks/stripe")
    .set("Stripe-Signature", "t=1,v1=forged")
    .send({ id: "evt_bad" });
  expect(r.status).toBe(400);
  expect(r.body.error).toBe("INVALID_SIGNATURE");
  expect(await bank.store.run((t) => t.list("webhookEvents"))).toHaveLength(0);
});
