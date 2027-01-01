package com.qimu.guide.ui.tour;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.qimu.guide.R;
import com.qimu.guide.net.TourSessionManager;
import com.qimu.guide.service.BleService;
import com.qimu.guide.service.TourReturnCoordinator;

/** Ending a tour does not depend on photo counts, Wi-Fi or gallery access. */
public class EndTourFragment extends Fragment implements TourReturnCoordinator.Listener {
    private final TourReturnCoordinator returns = TourReturnCoordinator.get();
    private final TourSessionManager sessions = TourSessionManager.get();
    private AlertDialog dialog;

    public EndTourFragment() {
        super(R.layout.fragment_end_tour);
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        view.findViewById(R.id.btn_end_tour).setOnClickListener(v -> confirmEndTour());
        view.findViewById(R.id.btn_back_to_dialogue).setOnClickListener(v -> {
            BottomNavigationView nav = requireActivity().findViewById(R.id.bottom_navigation);
            nav.setSelectedItemId(R.id.nav_dialogue);
        });
        render(returns.isActiveTourReturnInProgress(), "");
        returns.addListener(this);
    }

    private void confirmEndTour() {
        TourSessionManager.TourSession tour = sessions.current();
        if (tour == null || returns.isInProgress() || (dialog != null && dialog.isShowing())) return;
        BleService ble = BleService.getInstance();
        boolean connected = ble.canResetForReturn();
        Object connection = ble.getConnection();
        String address = ble.getConnectedAddress();
        boolean different = connected && !sessions.matchesTourGlasses(tour.sessionId, address);
        AlertDialog.Builder builder = new AlertDialog.Builder(requireContext())
                .setTitle(different ? R.string.end_tour_other_glasses_title
                        : connected ? R.string.end_tour_title : R.string.end_tour_offline_title)
                .setMessage(different ? R.string.end_tour_other_glasses_body
                        : connected ? R.string.end_tour_message : R.string.end_tour_offline_body)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(connected && !different ? R.string.end_tour_confirm : R.string.end_tour_anyway,
                        (d, which) -> {
                            if (sessions.current() != tour || returns.isInProgress()) return;
                            // Never act on a confirmation for a different connection or reset state.
                            if (connected != ble.canResetForReturn()
                                    || connection != ble.getConnection()
                                    || !TextUtils.equals(address, ble.getConnectedAddress())) {
                                d.dismiss();
                                confirmEndTour();
                                return;
                            }
                            if (!returns.beginReturn()) {
                                Toast.makeText(requireContext(), R.string.end_tour_unavailable,
                                        Toast.LENGTH_SHORT).show();
                            }
                        });
        if (!connected) {
            builder.setNeutralButton(R.string.end_tour_reconnect, (d, which) ->
                    ble.autoReconnectLastDevice());
        }
        dialog = builder.show();
    }

    private void render(boolean busy, String message) {
        View view = getView();
        if (view == null) return;
        view.findViewById(R.id.btn_end_tour).setEnabled(!busy && sessions.isActive());
        view.findViewById(R.id.btn_back_to_dialogue).setEnabled(!busy && sessions.isActive());
        view.findViewById(R.id.end_tour_progress).setVisibility(busy ? View.VISIBLE : View.GONE);
        TextView body = view.findViewById(R.id.end_tour_body);
        if (busy) body.setText(message);
        else body.setText(R.string.end_tour_body);
        BottomNavigationView nav = requireActivity().findViewById(R.id.bottom_navigation);
        if (nav != null) {
            nav.getMenu().findItem(R.id.nav_device).setEnabled(!busy);
            nav.getMenu().findItem(R.id.nav_dialogue).setEnabled(!busy && sessions.isActive());
            nav.getMenu().findItem(R.id.nav_end_tour).setEnabled(!busy && sessions.isActive());
        }
    }

    @Override public void onReturnStageChanged(String message) {
        if (returns.isActiveTourReturnInProgress()) {
            if (dialog != null) dialog.dismiss();
            render(true, message);
        }
    }

    @Override public void onReturnFinished(boolean reset, boolean closed, boolean cleaned) {
        if (!returns.isActiveTourReturn() || !isAdded()) return;
        render(false, "");
        if (returns.isIdleReturn()) return;
        int message = !cleaned ? R.string.end_tour_cleanup_warning
                : !reset ? R.string.end_tour_reset_warning
                : !closed ? R.string.end_tour_stop_warning : R.string.end_tour_done;
        Toast.makeText(requireContext(), message,
                reset && closed && cleaned ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
    }

    @Override public void onReturnFailed(String message) {
        if (!returns.isActiveTourReturn() || !isAdded()) return;
        render(false, "");
        dialog = new AlertDialog.Builder(requireContext())
                .setTitle(R.string.end_tour_failed)
                .setMessage(message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.end_tour_retry, (d, which) -> {
                    d.dismiss();
                    confirmEndTour();
                })
                .show();
    }

    @Override public void onDestroyView() {
        returns.removeListener(this);
        if (dialog != null) dialog.dismiss();
        dialog = null;
        super.onDestroyView();
    }
}
