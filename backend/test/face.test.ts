import { afterEach, describe, expect, it, vi } from "vitest";
import { FaceService, faceTemplatePath } from "../src/modules/security/face.js";
import { MemoryStore } from "./support/memory-store.js";

const VERSION = "v1-" + "a".repeat(64);

function unitVector(index: number): number[] {
  const vector = new Array<number>(512).fill(0);
  vector[index] = 1;
  return vector;
}

describe("FaceService.matchOwner", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("accepts any valid human face without matching the enrolled eKYC template", async () => {
    let call = 0;
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => {
        call++;
        return new Response(
          JSON.stringify({
            model: "buffalo_l",
            version: VERSION,
            embedding: call === 1 ? unitVector(0) : unitVector(1),
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        );
      }),
    );

    const face = new FaceService("https://face.test", Buffer.alloc(32, 1), 0.45, 0.05, 60_000);
    const template = await face.enroll("uid-1", "req-1", "image/jpeg", Buffer.from("selfie"), 1000);

    await expect(face.matchOwner(template, "image/jpeg", Buffer.from("other-person"))).resolves.toBeUndefined();
  });

  it("rejects images without a detected human face", async () => {
    let call = 0;
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => {
        call++;
        if (call === 1) {
          return new Response(
            JSON.stringify({ model: "buffalo_l", version: VERSION, embedding: unitVector(0) }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          );
        }
        return new Response(JSON.stringify({ detail: "FACE_NOT_FOUND" }), {
          status: 422,
          headers: { "Content-Type": "application/json" },
        });
      }),
    );

    const face = new FaceService("https://face.test", Buffer.alloc(32, 1), 0.45, 0.05, 60_000);
    const template = await face.enroll("uid-1", "req-1", "image/jpeg", Buffer.from("selfie"), 1000);

    await expect(face.matchOwner(template, "image/jpeg", Buffer.from("blank"))).rejects.toMatchObject({
      code: "FACE_NOT_FOUND",
      status: 422,
    });
  });

  it("signs in with any valid human face for an eligible customer", async () => {
    let call = 0;
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => {
        call++;
        return new Response(
          JSON.stringify({
            model: "buffalo_l",
            version: VERSION,
            embedding: call === 1 ? unitVector(0) : unitVector(1),
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        );
      }),
    );

    const face = new FaceService("https://face.test", Buffer.alloc(32, 1), 0.45, 0.05, 86_400_000);
    const now = Date.now();
    const template = await face.enroll("uid-1", "req-1", "image/jpeg", Buffer.from("selfie"), now);

    const store = new MemoryStore();
    await store.run(async (t) => {
      t.set("users/uid-1", { role: "CUSTOMER", status: "ACTIVE", active: true });
      t.set("ekycRequests/req-1", { customerUid: "uid-1", reviewStatus: "VERIFIED" });
      t.set(faceTemplatePath("uid-1"), template);
    });

    const result = await face.signIn(store, "127.0.0.1", "image/jpeg", Buffer.from("other-person"), async (uid) => `token:${uid}`);
    expect(result).toEqual({ customToken: "token:uid-1" });
  });
});
