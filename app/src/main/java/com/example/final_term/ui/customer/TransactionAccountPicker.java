package com.example.final_term.ui.customer;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ListPopupWindow;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.example.final_term.R;
import com.example.final_term.data.ReadModelResult;
import com.example.final_term.data.ReadModels.AccountSummary;
import com.example.final_term.data.ReadSummaryFormatter;
import com.example.final_term.databinding.ItemThemedDialogChoiceBinding;
import com.example.final_term.databinding.ViewTransactionAccountBinding;
import com.example.final_term.ui.common.AccountSourcePresentation;
import com.example.final_term.ui.common.ThemedDialogBuilder;
import com.example.final_term.ui.transaction.TransactionPresentation;

import java.util.ArrayList;
import java.util.List;

final class TransactionAccountPicker {
    private final ViewTransactionAccountBinding binding;
    private final Context context;
    private final EditText amountInput;
    private final TextView amountWarning;
    private final Runnable onChange;
    private final Selection selection = new Selection();
    private String ownerName = "";
    private boolean deposit;
    private boolean allowStripeSource;
    private boolean stripeSelected;
    private boolean editable = true;
    private AlertDialog dialog;
    private ListPopupWindow popupMenu;

    TransactionAccountPicker(ViewTransactionAccountBinding binding, EditText amountInput,
            TextView amountWarning, @Nullable String selectedId, Runnable onChange) {
        this.binding = binding;
        this.context = binding.getRoot().getContext();
        this.amountInput = amountInput;
        this.amountWarning = amountWarning;
        this.onChange = onChange;
        selection.id = selectedId;
        binding.changeAccount.setContentDescription(context.getString(R.string.transaction_account_change_description));
        binding.changeAccount.setOnClickListener(view -> showOptions());
        amountInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                renderAmountWarning();
            }
            @Override public void afterTextChanged(Editable text) { }
        });
        render();
    }

    void setRole(boolean deposit) {
        this.deposit = deposit;
        if (deposit) stripeSelected = false;
        binding.accountRole.setText(deposit
                ? R.string.transaction_account_deposit
                : allowStripeSource ? R.string.payment_method_label : R.string.source_account);
        binding.fundingMethod.setVisibility(deposit ? View.VISIBLE : View.GONE);
        dismiss();
        updateView();
    }

    void setAllowStripeSource(boolean allow) {
        this.allowStripeSource = allow;
        if (!allow) stripeSelected = false;
        if (allow) {
            binding.accountBalance.setTextSize(18);
            binding.accountName.setTextSize(13);
            binding.changeAccount.setText(null);
            binding.changeAccount.setContentDescription(context.getString(R.string.payment_source_change_description));
            int pad = dp(16);
            binding.changeAccount.setPaddingRelative(pad, 0, pad, 0);
            binding.changeAccount.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    0, 0, R.drawable.ic_payment_source_dropdown, 0);
            binding.getRoot().setOnClickListener(view -> {
                if (editable) showOptions();
            });
        } else {
            binding.changeAccount.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0);
            binding.getRoot().setOnClickListener(null);
            binding.getRoot().setClickable(false);
        }
        updateView();
    }

    boolean isStripeSelected() {
        return allowStripeSource && stripeSelected;
    }

    void setEditable(boolean editable) {
        this.editable = editable;
        if (!editable) dismiss();
        binding.changeAccount.setEnabled(editable && (allowStripeSource || selection.status == ReadModelResult.Status.SUCCESS));
    }

    void clear() {
        dismiss();
        ownerName = "";
        selection.id = null;
        setAccounts(ReadModelResult.loading());
    }

    void setOwnerName(@Nullable String fullName) {
        String name = fullName == null ? "" : fullName.trim();
        if (ownerName.equals(name)) return;
        ownerName = name;
        dismiss();
        render();
    }

    void setAccounts(ReadModelResult<List<AccountSummary>> result) {
        selection.update(result);
        if (allowStripeSource && (selection.status == ReadModelResult.Status.SUCCESS || selection.status == ReadModelResult.Status.EMPTY)
                && selection.accounts.isEmpty()) {
            stripeSelected = true;
        }
        updateView();
    }

    @Nullable String selectedId() {
        return selection.id;
    }

    @Nullable AccountSummary selectedAccount() {
        return selection.status == ReadModelResult.Status.SUCCESS ? selection.selected() : null;
    }

    boolean exceedsAvailable(long amount) {
        AccountSummary account = selectedAccount();
        return !deposit && account != null && account.availableMinor != null && amount > account.availableMinor;
    }

    String label(AccountSummary account) {
        if (!deposit) {
            return AccountSourcePresentation.number(context, account.id, account.accountNumber);
        }
        String type = context.getString(R.string.transaction_account_checking);
        return account.accountNumber.isEmpty()
                ? TransactionPresentation.maskAccountLabel(account.id, type)
                : context.getString(R.string.transaction_account_name, type, account.accountNumber);
    }

    private String balance(AccountSummary account) {
        if (account.availableMinor == null) {
            return context.getString(R.string.transaction_account_balance_unknown);
        }
        return ReadSummaryFormatter.formatCurrency(account.availableMinor, account.currency);
    }

    private void updateView() {
        render();
        onChange.run();
    }

    private void render() {
        if (isStripeSelected()) {
            binding.accountBalance.setText(R.string.payment_source_stripe);
            binding.accountBalance.setVisibility(View.VISIBLE);
            binding.accountBalance.setContentDescription(null);
            AccountSummary account = selection.selected();
            if (account != null) {
                binding.accountName.setText(context.getString(R.string.transaction_account_name, label(account), balance(account)));
                binding.accountName.setVisibility(View.VISIBLE);
            } else {
                binding.accountName.setVisibility(View.GONE);
            }
            binding.accountStatus.setVisibility(View.GONE);
            binding.changeAccount.setVisibility(View.VISIBLE);
            binding.changeAccount.setText(null);
            binding.changeAccount.setEnabled(editable);
            renderAmountWarning();
            return;
        }
        binding.accountName.setVisibility(View.VISIBLE);
        AccountSummary account = selection.selected();
        if (account != null) {
            binding.accountName.setText(label(account));
        } else {
            int text = R.string.transaction_account_choose;
            if (selection.status == ReadModelResult.Status.LOADING) text = R.string.transaction_account_loading;
            else if (selection.status == ReadModelResult.Status.ERROR) text = R.string.transaction_account_load_error;
            else if (selection.accounts.isEmpty()) text = R.string.transaction_account_unavailable;
            binding.accountName.setText(text);
        }
        String amount = account != null && !deposit ? balance(account) : null;
        showText(binding.accountBalance, amount);
        binding.accountBalance.setContentDescription(amount == null ? null
                : account.availableMinor == null
                    ? context.getString(R.string.transaction_account_balance_unavailable_description)
                    : context.getString(R.string.transaction_account_available, amount));
        String status = null;
        if (selection.status == ReadModelResult.Status.CACHED) {
            status = context.getString(R.string.transaction_account_cached);
        } else if ("".equals(selection.id)) {
            status = context.getString(R.string.transaction_account_reselect);
        }
        showText(binding.accountStatus, status);
        boolean canChoose = allowStripeSource || selection.accounts.size() > 1 || (account == null && !selection.accounts.isEmpty());
        binding.changeAccount.setVisibility(canChoose ? View.VISIBLE : View.GONE);
        if (allowStripeSource) {
            binding.changeAccount.setText(null);
        } else {
            binding.changeAccount.setText(account == null ? R.string.transaction_account_choose : R.string.transaction_account_change);
        }
        binding.changeAccount.setEnabled(editable && (allowStripeSource || selection.status == ReadModelResult.Status.SUCCESS));
        renderAmountWarning();
    }

    private void renderAmountWarning() {
        String input = amountInput.getText().toString().trim();
        boolean insufficient = Phase2Presentation.validRequestAmount(input)
                && exceedsAvailable(Long.parseLong(input));
        amountWarning.setVisibility(insufficient ? View.VISIBLE : View.GONE);
    }

    private static void showText(TextView textView, @Nullable String text) {
        textView.setText(text);
        textView.setVisibility(text == null ? View.GONE : View.VISIBLE);
    }

    private void showOptions() {
        if (allowStripeSource) {
            showDropdownOptions();
            return;
        }
        List<AccountSummary> options = selection.accounts;
        CharSequence[] labels = new CharSequence[options.size()];
        int checked = -1;
        for (int i = 0; i < options.size(); i++) {
            AccountSummary option = options.get(i);
            String name = label(option);
            labels[i] = deposit ? name : balance(option) + "\n" + name;
            if (option.id.equals(selection.id)) checked = i;
        }
        dialog = new ThemedDialogBuilder(context)
                .setTitle(R.string.transaction_account_choose)
                .setSingleChoiceItems(labels, checked, (choiceDialog, position) -> {
                    String chosenId = options.get(position).id;
                    if (editable && selection.status == ReadModelResult.Status.SUCCESS
                            && selection.accounts.stream().anyMatch(account -> account.id.equals(chosenId))) {
                        selection.id = chosenId;
                        updateView();
                    }
                    dismiss();
                })
                .show();
    }

    private void showDropdownOptions() {
        if (!editable) return;
        dismiss();
        boolean showAccounts = selection.status == ReadModelResult.Status.SUCCESS && !selection.accounts.isEmpty();
        List<AccountSummary> options = showAccounts ? selection.accounts : List.of();
        List<String> labels = new ArrayList<>();
        labels.add(context.getString(R.string.payment_source_stripe));
        int checked = isStripeSelected() ? 0 : -1;
        if (showAccounts) {
            for (AccountSummary account : options) {
                String number = AccountSourcePresentation.number(context, account.id, account.accountNumber);
                if (!isStripeSelected() && account.id.equals(selection.id)) {
                    checked = labels.size();
                }
                labels.add(context.getString(R.string.transaction_account_name,
                        context.getString(R.string.transaction_account_checking), number));
            }
        } else {
            int label = selection.status == ReadModelResult.Status.LOADING ? R.string.transaction_account_loading
                    : selection.status == ReadModelResult.Status.ERROR ? R.string.transaction_account_load_error
                    : R.string.transaction_account_unavailable;
            labels.add(context.getString(label));
        }

        int selectedPosition = checked;
        ArrayAdapter<String> adapter = new ArrayAdapter<>(context, R.layout.item_themed_dialog_choice, labels) {
            @Override public boolean areAllItemsEnabled() { return showAccounts; }
            @Override public boolean isEnabled(int position) { return position == 0 || showAccounts; }

            @NonNull @Override public View getView(int position, @Nullable View view, @NonNull ViewGroup parent) {
                ItemThemedDialogChoiceBinding row = view == null
                        ? ItemThemedDialogChoiceBinding.inflate(LayoutInflater.from(getContext()), parent, false)
                        : ItemThemedDialogChoiceBinding.bind(view);
                boolean selected = position == selectedPosition;
                row.choiceLabel.setText(getItem(position));
                row.choiceLabel.setTextColor(ContextCompat.getColor(getContext(),
                        selected ? R.color.navy_deep : isEnabled(position) ? R.color.ink : R.color.ink_muted));
                row.choiceCheckIcon.setVisibility(selected ? View.VISIBLE : View.INVISIBLE);
                row.getRoot().setSelected(selected);
                return row.getRoot();
            }
        };

        ListPopupWindow menu = new ListPopupWindow(context);
        popupMenu = menu;
        View anchor = binding.getRoot();
        menu.setAnchorView(anchor);
        menu.setWidth(anchor.getWidth());
        menu.setVerticalOffset(dp(4));
        menu.setModal(true);
        menu.setBackgroundDrawable(ContextCompat.getDrawable(context, R.drawable.bg_nimbus_dropdown_popup));
        menu.setAdapter(adapter);
        menu.setOnItemClickListener((parent, view, position, id) -> {
            dismiss();
            if (!editable) return;
            if (position == 0) {
                stripeSelected = true;
                updateView();
            } else if (showAccounts) {
                stripeSelected = false;
                selection.id = options.get(position - 1).id;
                updateView();
            }
        });
        menu.setOnDismissListener(() -> {
            if (popupMenu == menu) popupMenu = null;
        });
        menu.show();
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    void dismiss() {
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        if (popupMenu != null) {
            popupMenu.dismiss();
            popupMenu = null;
        }
    }

    static final class Selection {
        // Null allows the initial default. Empty means the user must choose again.
        @Nullable String id;
        List<AccountSummary> accounts = List.of();
        ReadModelResult.Status status = ReadModelResult.Status.LOADING;

        void update(ReadModelResult<List<AccountSummary>> result) {
            status = result.getStatus();
            List<AccountSummary> eligible = new ArrayList<>();
            if (result.getData() != null) {
                for (AccountSummary account : result.getData()) {
                    if ("ACTIVE".equalsIgnoreCase(account.status)
                            && "CHECKING".equalsIgnoreCase(account.type)
                            && "VND".equalsIgnoreCase(account.currency)) {
                        eligible.add(account);
                    }
                }
            }
            accounts = eligible;
            if (status == ReadModelResult.Status.SUCCESS || status == ReadModelResult.Status.EMPTY) {
                if (id == null && !accounts.isEmpty()) id = accounts.get(0).id;
                else if (id != null && selected() == null) id = "";
            }
        }

        @Nullable AccountSummary selected() {
            for (AccountSummary account : accounts) {
                if (account.id.equals(id)) return account;
            }
            return null;
        }
    }
}
