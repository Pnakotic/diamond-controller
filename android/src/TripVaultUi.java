package app.asx.adaptercheck;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Modular Android UI dialogs for Trip Notes & Tags editing and Multi-Trip Trends / DPF Regen Analytics.
 * Uses streaming summary-only loading (#156) and lifecycle/session guards (#161).
 */
final class TripVaultUi {
    interface NotesSaveCallback {
        void onSave(String notes, String tags);
    }

    interface ExportMarkdownCallback {
        void onExport(String markdown, String fileName);
    }

    interface UiGuard {
        boolean isAlive();
    }

    interface DialogTracker {
        void onDialogShown(AlertDialog dialog);
    }

    private TripVaultUi() {}

    static void showNotesTagsDialog(Context ctx, UiTheme theme, TripRecorder.TripSummary trip,
                                    NotesSaveCallback onSave) {
        showNotesTagsDialog(ctx, theme, trip, onSave, null);
    }

    static AlertDialog showNotesTagsDialog(Context ctx, UiTheme theme, TripRecorder.TripSummary trip,
                                           NotesSaveCallback onSave, DialogTracker tracker) {
        if (ctx == null || theme == null || trip == null || onSave == null) return null;
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 18), dp(ctx, 12), dp(ctx, 18), dp(ctx, 8));

        TextView tagLbl = new TextView(ctx);
        tagLbl.setText("Tags (comma-separated, e.g. commute, highway, dpf-regen)");
        tagLbl.setTextSize(12);
        tagLbl.setTypeface(Typeface.DEFAULT_BOLD);
        tagLbl.setTextColor(theme.textSecondary);
        body.addView(tagLbl);

        EditText tagInput = new EditText(ctx);
        tagInput.setSingleLine(true);
        tagInput.setHint("commute, highway, dpf-regen, towing");
        tagInput.setText(trip.tags);
        tagInput.setTextColor(theme.textPrimary);
        tagInput.setHintTextColor(theme.textSecondary);
        body.addView(tagInput);

        TextView noteLbl = new TextView(ctx);
        noteLbl.setText("Trip notes");
        noteLbl.setTextSize(12);
        noteLbl.setTypeface(Typeface.DEFAULT_BOLD);
        noteLbl.setTextColor(theme.textSecondary);
        noteLbl.setPadding(0, dp(ctx, 10), 0, 0);
        body.addView(noteLbl);

        EditText noteInput = new EditText(ctx);
        noteInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        noteInput.setMinLines(3);
        noteInput.setMaxLines(6);
        noteInput.setHint("Weather, route observations, DPF regen behavior, fuel fill-up…");
        noteInput.setText(trip.notes);
        noteInput.setTextColor(theme.textPrimary);
        noteInput.setHintTextColor(theme.textSecondary);
        body.addView(noteInput);

        AlertDialog dlg = new AlertDialog.Builder(ctx, theme.dialogTheme())
                .setTitle("Trip Notes & Tags")
                .setView(body)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    String newNotes = noteInput.getText().toString().trim();
                    String newTags = TripRecorder.normalizeTags(tagInput.getText().toString());
                    onSave.onSave(newNotes, newTags);
                })
                .show();
        if (tracker != null) tracker.onDialogShown(dlg);
        return dlg;
    }

    static void showTrendsDialog(Context ctx, UiTheme theme, File tripsDir,
                                 UiGuard guard, ExportMarkdownCallback onExportMd) {
        showTrendsDialog(ctx, theme, tripsDir, guard, onExportMd, null);
    }

    static void showTrendsDialog(Context ctx, UiTheme theme, File tripsDir,
                                 UiGuard guard, ExportMarkdownCallback onExportMd, DialogTracker tracker) {
        if (ctx == null || theme == null || tripsDir == null) return;
        Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            // Stream compact summaries only — zero Sample arrays retained in heap (#156).
            List<TripRecorder.TripSummary> allSummaries = TripTrends.loadDirectorySummaries(tripsDir);
            TripTrends.Report initial = TripTrends.analyze(allSummaries, "", "");
            ui.post(() -> {
                if (guard != null && !guard.isAlive()) return;
                presentTrendsDialog(ctx, theme, allSummaries, initial, guard, onExportMd, tracker);
            });
        }, "trip-trends-load").start();
    }

    private static void presentTrendsDialog(Context ctx, UiTheme theme,
                                            List<TripRecorder.TripSummary> allSummaries,
                                            TripTrends.Report initial,
                                            UiGuard guard,
                                            ExportMarkdownCallback onExportMd,
                                            DialogTracker tracker) {
        if (guard != null && !guard.isAlive()) return;
        ScrollView scroll = new ScrollView(ctx);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));
        scroll.addView(root);

        final String[] activeProfile = {""};
        final String[] activeTag = {""};
        final TripTrends.Report[] latestReport = {initial};

        LinearLayout contentBox = new LinearLayout(ctx);
        contentBox.setOrientation(LinearLayout.VERTICAL);

        if (initial.availableProfiles.size() > 1 || !initial.availableTags.isEmpty()) {
            LinearLayout filterBar = new LinearLayout(ctx);
            filterBar.setOrientation(LinearLayout.VERTICAL);
            filterBar.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
            filterBar.setBackground(theme.borderedPanel(theme.surfaceMuted, theme.border, dp(ctx, 10), dp(ctx, 1)));

            if (initial.availableProfiles.size() > 1) {
                List<String> profOpts = new ArrayList<>();
                profOpts.add("All vehicles");
                profOpts.addAll(initial.availableProfiles);
                Spinner profSpin = new Spinner(ctx);
                profSpin.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, profOpts));
                profSpin.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                    @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                        activeProfile[0] = pos == 0 ? "" : profOpts.get(pos);
                        latestReport[0] = TripTrends.analyze(allSummaries, activeProfile[0], activeTag[0]);
                        renderTrendsContent(ctx, theme, contentBox, latestReport[0]);
                    }
                    @Override public void onNothingSelected(AdapterView<?> p) {}
                });
                filterBar.addView(profSpin);
            }

            if (!initial.availableTags.isEmpty()) {
                List<String> tagOpts = new ArrayList<>();
                tagOpts.add("All tags");
                tagOpts.addAll(initial.availableTags);
                Spinner tagSpin = new Spinner(ctx);
                tagSpin.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, tagOpts));
                tagSpin.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                    @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                        activeTag[0] = pos == 0 ? "" : tagOpts.get(pos);
                        latestReport[0] = TripTrends.analyze(allSummaries, activeProfile[0], activeTag[0]);
                        renderTrendsContent(ctx, theme, contentBox, latestReport[0]);
                    }
                    @Override public void onNothingSelected(AdapterView<?> p) {}
                });
                filterBar.addView(tagSpin);
            }
            root.addView(filterBar);
        }

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = dp(ctx, 8);
        root.addView(contentBox, clp);

        renderTrendsContent(ctx, theme, contentBox, initial);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx, theme.dialogTheme())
                .setTitle("Trip Trends & DPF Analytics")
                .setView(scroll)
                .setNegativeButton("Close", null);
        if (onExportMd != null && initial.tripCount > 0) {
            b.setPositiveButton("Export Markdown (.md)", (d, w) -> {
                if (guard != null && !guard.isAlive()) return;
                TripTrends.Report rep = latestReport[0];
                if (rep != null && rep.tripCount > 0) {
                    onExportMd.onExport(rep.formatMarkdownReport(), rep.suggestedFileName());
                }
            });
        }
        AlertDialog dlg = b.show();
        if (tracker != null) tracker.onDialogShown(dlg);
    }

    private static void renderTrendsContent(Context ctx, UiTheme theme, LinearLayout box, TripTrends.Report r) {
        box.removeAllViews();
        if (r == null || r.tripCount == 0) {
            TextView tv = new TextView(ctx);
            tv.setText(r != null && r.excludedPartialCount > 0
                    ? ("No complete trips match the selected filter (" + r.excludedPartialCount + " partial/truncated trip(s) excluded).")
                    : "No saved trips match the selected filter.");
            tv.setTextSize(13);
            tv.setTextColor(theme.textSecondary);
            box.addView(tv);
            return;
        }

        LinearLayout kpiCard = new LinearLayout(ctx);
        kpiCard.setOrientation(LinearLayout.VERTICAL);
        kpiCard.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        kpiCard.setBackground(theme.borderedPanel(theme.accentSoft, theme.accent, dp(ctx, 10), dp(ctx, 1)));

        TextView head = new TextView(ctx);
        head.setText(r.headline());
        head.setTextSize(14);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(theme.accentSoftText);
        kpiCard.addView(head);

        StringBuilder details = new StringBuilder();
        details.append(String.format(Locale.ROOT, "Moving %s · Idle %s · Peak %.0f km/h",
                TripRecorder.formatDuration(r.totalMovingMs),
                TripRecorder.formatDuration(r.totalIdleMs),
                r.maxSpeedKmh));
        if (r.totalElevationGainM > 0.5) {
            details.append(String.format(Locale.ROOT, " · Climb +%.0f m", r.totalElevationGainM));
        }
        if (r.hasFuelEconomy) {
            details.append(String.format(Locale.ROOT, "\nFuel: %.1f L/100 km avg%s (%.1f/%.1f km measured · %.1f L total",
                    r.overallFuelL100Km, r.fuelAggregateEstimated ? " [est.]" : "",
                    r.fuelCoveredDistanceKm, r.totalDistanceKm, r.totalFuelLiters));
            if (r.fuelSeries.length > 0) {
                details.append(String.format(Locale.ROOT, " · Best %.1f · Worst %.1f",
                        r.bestFuelL100Km, r.worstFuelL100Km));
            }
            details.append(")");
        }
        if (r.excludedPartialCount > 0) {
            details.append("\nExcluded ").append(r.excludedPartialCount)
                   .append(r.excludedPartialCount == 1 ? " partial/truncated trip." : " partial/truncated trips.");
        }
        TextView detView = new TextView(ctx);
        detView.setText(details.toString());
        detView.setTextSize(12);
        detView.setTextColor(theme.textSecondary);
        detView.setPadding(0, dp(ctx, 4), 0, 0);
        kpiCard.addView(detView);
        box.addView(kpiCard);

        if (r.fuelSeries.length >= 2) {
            LinearLayout sparkCard = new LinearLayout(ctx);
            sparkCard.setOrientation(LinearLayout.VERTICAL);
            sparkCard.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
            sparkCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(ctx, 10), dp(ctx, 1)));
            TextView st = new TextView(ctx);
            st.setText(String.format(Locale.ROOT, "Fuel Economy Trend (L/100 km · %d trips)", r.fuelSeries.length));
            st.setTextSize(12.5f);
            st.setTypeface(Typeface.DEFAULT_BOLD);
            st.setTextColor(theme.textPrimary);
            sparkCard.addView(st);

            List<Double> pts = new ArrayList<>(r.fuelSeries.length);
            for (double v : r.fuelSeries) pts.add(Double.valueOf(v));
            SparklineView spark = new SparklineView(ctx, pts, theme.accent, theme.border);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(ctx, 54));
            slp.topMargin = dp(ctx, 6);
            sparkCard.addView(spark, slp);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(ctx, 8);
            box.addView(sparkCard, lp);
        }

        LinearLayout dpfCard = new LinearLayout(ctx);
        dpfCard.setOrientation(LinearLayout.VERTICAL);
        dpfCard.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        boolean highlightDpf = r.dpfRegenCount > 0 || (!r.dpfIntervalsAmbiguous && r.vehicleDpfRegenCount > 0);
        dpfCard.setBackground(theme.borderedPanel(
                highlightDpf ? theme.amberBg : theme.surface,
                highlightDpf ? theme.amberText : theme.border, dp(ctx, 10), dp(ctx, 1)));

        TextView dt = new TextView(ctx);
        dt.setText("Diesel DPF High-Temp Candidate Analytics (>= 550 °C)");
        dt.setTextSize(13);
        dt.setTypeface(Typeface.DEFAULT_BOLD);
        dt.setTextColor(highlightDpf ? theme.amberText : theme.textPrimary);
        dpfCard.addView(dt);

        StringBuilder dpfTxt = new StringBuilder();
        if (r.dpfTripsMonitored == 0 && r.vehicleDpfRegenCount == 0) {
            dpfTxt.append("No diesel trips with Catalyst / DPF temperature recorded in matching trips.");
        } else {
            if (r.dpfTripsMonitored > 0) {
                dpfTxt.append(String.format(Locale.ROOT,
                        "Diesel trips monitored: %d · Peak DPF temp: %.0f °C\nQualifying candidate trips: %d",
                        r.dpfTripsMonitored, r.peakDpfTempC, r.dpfRegenCount));
                if (r.dpfExcursionTotal > r.dpfRegenCount) {
                    dpfTxt.append(" (").append(r.dpfExcursionTotal).append(" separate excursions)");
                }
            }
            if (r.dpfIntervalsAmbiguous) {
                if (dpfTxt.length() > 0) dpfTxt.append('\n');
                if (r.dpfIntervalsUnassigned) {
                    dpfTxt.append("Distance intervals omitted for unassigned \"OBD Vehicle\" — assign a vehicle profile when starting a trip to enable per-vehicle mileage.");
                } else {
                    dpfTxt.append("Distance intervals omitted across multiple vehicles — filter to one vehicle.");
                }
            } else {
                String scopeLbl = r.tagFilter.isEmpty() ? "full vehicle km" : "full vehicle km across all tags";
                if (r.vehicleDpfRegenCount >= 2 && r.avgKmBetweenRegens > 0.1) {
                    if (dpfTxt.length() > 0) dpfTxt.append('\n');
                    dpfTxt.append(String.format(Locale.ROOT, "Avg interval (%s): %.1f km", scopeLbl, r.avgKmBetweenRegens));
                }
                if (r.vehicleDpfRegenCount >= 1 && !r.lastRegenIso.isEmpty()) {
                    if (dpfTxt.length() > 0) dpfTxt.append('\n');
                    dpfTxt.append(String.format(Locale.ROOT, "Distance since last qualifying trip (%s): %.1f km (ended: %s)",
                            scopeLbl, r.kmSinceLastRegen, r.lastRegenIso));
                }
            }
        }
        if (r.unknownFuelDpfCandidates > 0) {
            dpfTxt.append("\n").append(r.unknownFuelDpfCandidates)
                  .append(" unknown-fuel trip(s) >= 550 °C excluded from diesel DPF stats.");
        }
        TextView dv = new TextView(ctx);
        dv.setText(dpfTxt.toString());
        dv.setTextSize(12);
        dv.setTextColor(theme.textSecondary);
        dv.setPadding(0, dp(ctx, 4), 0, 0);
        dpfCard.addView(dv);

        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
        dlp.topMargin = dp(ctx, 8);
        box.addView(dpfCard, dlp);

        if (r.totalAlerts > 0) {
            LinearLayout alCard = new LinearLayout(ctx);
            alCard.setOrientation(LinearLayout.VERTICAL);
            alCard.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
            alCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(ctx, 10), dp(ctx, 1)));
            TextView at = new TextView(ctx);
            at.setText("Alert Trends (" + r.totalAlerts + " total · " + r.criticalAlerts + " critical)");
            at.setTextSize(12.5f);
            at.setTypeface(Typeface.DEFAULT_BOLD);
            at.setTextColor(r.criticalAlerts > 0 ? theme.rust : theme.textPrimary);
            alCard.addView(at);

            StringBuilder ab = new StringBuilder();
            for (Map.Entry<String, Integer> e : r.alertsBySensor.entrySet()) {
                if (ab.length() > 0) ab.append('\n');
                ab.append("• ").append(e.getKey()).append(": ").append(e.getValue());
            }
            TextView av = new TextView(ctx);
            av.setText(ab.toString());
            av.setTextSize(12);
            av.setTextColor(theme.textSecondary);
            av.setPadding(0, dp(ctx, 4), 0, 0);
            alCard.addView(av);

            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
            alp.topMargin = dp(ctx, 8);
            box.addView(alCard, alp);
        }
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
