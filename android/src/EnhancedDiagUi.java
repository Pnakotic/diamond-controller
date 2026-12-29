package app.asx.adaptercheck;

import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/**
 * Modular Android UI renderers for v1.5.0 read-only Enhanced 4N13 Mode 21 diagnostics
 * and ETACS Live Data / Companion Body Modules status cards.
 */
final class EnhancedDiagUi {
    private EnhancedDiagUi() {}

    static void renderEnhancedEngineCard(Context ctx, LinearLayout container, UiTheme theme,
                                         EnhancedEngineScan.Report r, Runnable onExportTxt) {
        if (ctx == null || container == null || theme == null || r == null) return;
        LinearLayout banner = new LinearLayout(ctx);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
        boolean hasChanges = !r.changeLog.isEmpty();
        banner.setBackground(theme.borderedPanel(
                hasChanges ? theme.amberBg : theme.accentSoft,
                hasChanges ? theme.amberText : theme.accent, dp(ctx, 14), dp(ctx, 1)));

        TextView head = new TextView(ctx);
        head.setText((r.liveActive ? "LIVE · " : "") + r.scope.title);
        head.setTextSize(15);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(hasChanges ? theme.amberText : theme.accentSoftText);
        banner.addView(head);

        StringBuilder sub = new StringBuilder();
        sub.append(r.headline());
        sub.append("\nECU ").append(r.txId).append(" → ").append(r.rxId)
           .append(" · Session: ").append(r.sessionUsed);
        if (!r.statusNote.isEmpty()) sub.append('\n').append(r.statusNote);
        sub.append("\nStrictly read-only Mode 21 capture · raw payload bytes shown verbatim.");
        TextView subView = new TextView(ctx);
        subView.setText(sub.toString());
        subView.setTextSize(12);
        subView.setTextColor(theme.textSecondary);
        subView.setPadding(0, dp(ctx, 4), 0, 0);
        banner.addView(subView);

        if (!r.liveActive && onExportTxt != null) {
            Button exportBtn = makeButton(ctx, theme, "Export VIN-masked capture (.txt)",
                    theme.accent, theme.accentText, v -> onExportTxt.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(ctx, 8);
            banner.addView(exportBtn, lp);
        }
        container.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        // Live byte/bit transition feed
        if (!r.changeLog.isEmpty()) {
            LinearLayout logCard = makeCard(ctx, theme, theme.amberBg, theme.amberText);
            TextView lt = new TextView(ctx);
            lt.setText(r.totalObservedChanges > r.changeLog.size()
                    ? ("Live Byte / Bit Transitions (latest " + r.changeLog.size() + " of " + r.totalObservedChanges + " observed)")
                    : ("Live Byte / Bit Transitions (" + r.changeLog.size() + ")"));
            lt.setTextSize(13);
            lt.setTypeface(Typeface.DEFAULT_BOLD);
            lt.setTextColor(theme.amberText);
            logCard.addView(lt);

            int total = r.changeLog.size();
            int start = Math.max(0, total - 12);
            StringBuilder feed = new StringBuilder();
            for (int i = total - 1; i >= start; i--) {
                EnhancedEngineScan.ChangeEvent ev = r.changeLog.get(i);
                if (feed.length() > 0) feed.append('\n');
                feed.append(String.format(Locale.ROOT, "+%.1fs  %s  %s",
                        ev.elapsedMs / 1000.0, ev.pidHex, ev.detail));
            }
            TextView feedView = new TextView(ctx);
            feedView.setText(feed.toString());
            feedView.setTypeface(Typeface.MONOSPACE);
            feedView.setTextSize(11.5f);
            feedView.setTextColor(theme.textPrimary);
            feedView.setPadding(0, dp(ctx, 4), 0, 0);
            logCard.addView(feedView);
            container.addView(logCard, cardLp(ctx, 8));
        }

        // Grouped responding Mode 21 blocks
        List<EnhancedEngineScan.PidReading> okList = r.respondingReadings();
        if (okList.isEmpty()) {
            LinearLayout emptyCard = makeCard(ctx, theme, theme.surface, theme.border);
            TextView ev = new TextView(ctx);
            ev.setText("No Mode 21 blocks returned positive (61 xx) replies.\n"
                    + (r.nrcCount > 0 ? (r.nrcCount + " blocks returned ECU NRC codes (see raw log or export).")
                    : "Ensure ignition is ON and engine ECU (7E0) is awake."));
            ev.setTextSize(12.5f);
            ev.setTextColor(theme.textSecondary);
            emptyCard.addView(ev);
            container.addView(emptyCard, cardLp(ctx, 8));
            return;
        }

        String currentGroup = null;
        LinearLayout groupCard = null;
        for (EnhancedEngineScan.PidReading rd : okList) {
            if (!rd.group.equals(currentGroup)) {
                currentGroup = rd.group;
                groupCard = makeCard(ctx, theme, theme.surface, theme.border);
                TextView gt = new TextView(ctx);
                gt.setText(currentGroup);
                gt.setTextSize(13.5f);
                gt.setTypeface(Typeface.DEFAULT_BOLD);
                gt.setTextColor(theme.accent);
                groupCard.addView(gt);
                container.addView(groupCard, cardLp(ctx, 8));
            }
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(ctx, 8), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6));
            if (rd.stale()) {
                row.setBackground(theme.borderedPanel(theme.rustBg, theme.rust, dp(ctx, 8), dp(ctx, 1)));
            } else if (rd.changed()) {
                row.setBackground(theme.borderedPanel(theme.amberBg, theme.amberText, dp(ctx, 8), dp(ctx, 1)));
            } else {
                row.setBackground(theme.borderedPanel(theme.surfaceMuted, theme.border, dp(ctx, 8), dp(ctx, 1)));
            }

            TextView title = new TextView(ctx);
            String titleStr = rd.pidHex + " · " + rd.name + " (" + rd.byteCount() + " B)";
            if (rd.stale()) {
                titleStr += String.format(Locale.ROOT, "  [STALE: %s · last good +%.1fs]",
                        rd.staleReason.isEmpty() ? "no reply" : rd.staleReason,
                        rd.lastFreshElapsedMs / 1000.0);
            }
            title.setText(titleStr);
            title.setTextSize(12.5f);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(rd.stale() ? theme.rust : (rd.changed() ? theme.amberText : theme.textPrimary));
            row.addView(title);

            TextView hex = new TextView(ctx);
            hex.setText(rd.rawHex);
            hex.setTypeface(Typeface.MONOSPACE);
            hex.setTextSize(11.5f);
            hex.setTextColor(theme.textPrimary);
            hex.setPadding(0, dp(ctx, 2), 0, 0);
            row.addView(hex);

            if (!rd.diffSummary.isEmpty()) {
                TextView diff = new TextView(ctx);
                diff.setText("Δ " + rd.diffSummary + (rd.changeCount > 0 ? ("  (" + rd.changeCount + "×)") : ""));
                diff.setTypeface(Typeface.MONOSPACE);
                diff.setTextSize(11f);
                diff.setTextColor(theme.amberText);
                diff.setPadding(0, dp(ctx, 2), 0, 0);
                row.addView(diff);
            }
            groupCard.addView(row, cardLp(ctx, 6));
        }

        if (r.nrcCount > 0) {
            TextView nrcNote = new TextView(ctx);
            nrcNote.setText(r.nrcCount + " probed PIDs returned negative ECU responses (NRC). Tap Show raw log or Export (.txt) for full NRC breakdown.");
            nrcNote.setTextSize(11.5f);
            nrcNote.setTextColor(theme.textSecondary);
            nrcNote.setPadding(dp(ctx, 4), dp(ctx, 6), dp(ctx, 4), 0);
            container.addView(nrcNote);
        }
    }

    static void renderEtacsLiveCard(Context ctx, LinearLayout container, UiTheme theme,
                                    EtacsLiveData.Report r, Runnable onExportTxt) {
        if (ctx == null || container == null || theme == null || r == null) return;
        LinearLayout banner = new LinearLayout(ctx);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
        boolean hasToggles = !r.toggles.isEmpty();
        boolean allStale = r.totalRespondingPids() == 0 && r.totalStalePids() > 0;
        banner.setBackground(theme.borderedPanel(
                allStale ? theme.rustBg : (hasToggles ? theme.amberBg : theme.accentSoft),
                allStale ? theme.rust : (hasToggles ? theme.amberText : theme.accent), dp(ctx, 14), dp(ctx, 1)));

        TextView head = new TextView(ctx);
        head.setText((r.liveActive ? "LIVE · " : "") + r.mode.title);
        head.setTextSize(15);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(allStale ? theme.rust : (hasToggles ? theme.amberText : theme.accentSoftText));
        banner.addView(head);

        StringBuilder sub = new StringBuilder();
        sub.append(r.headline());
        if (!r.statusNote.isEmpty()) sub.append('\n').append(r.statusNote);
        sub.append("\nStrictly read-only Mode 21 · ETACS coding tables (21 B0/B2) excluded from live watch.");
        TextView subView = new TextView(ctx);
        subView.setText(sub.toString());
        subView.setTextSize(12);
        subView.setTextColor(theme.textSecondary);
        subView.setPadding(0, dp(ctx, 4), 0, 0);
        banner.addView(subView);

        if (!r.liveActive && onExportTxt != null) {
            Button exportBtn = makeButton(ctx, theme, "Export VIN-masked capture (.txt)",
                    theme.accent, theme.accentText, v -> onExportTxt.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(ctx, 8);
            banner.addView(exportBtn, lp);
        }
        container.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        // Real-time switch / bit toggle feed
        if (!r.toggles.isEmpty()) {
            LinearLayout togCard = makeCard(ctx, theme, theme.amberBg, theme.amberText);
            TextView tt = new TextView(ctx);
            tt.setText(r.totalObservedToggles > r.toggles.size()
                    ? ("Detected Switch / Bit Toggles (latest " + r.toggles.size() + " of " + r.totalObservedToggles + " observed)")
                    : ("Detected Switch / Bit Toggles (" + r.toggles.size() + ")"));
            tt.setTextSize(13);
            tt.setTypeface(Typeface.DEFAULT_BOLD);
            tt.setTextColor(theme.amberText);
            togCard.addView(tt);

            int total = r.toggles.size();
            int start = Math.max(0, total - 14);
            StringBuilder feed = new StringBuilder();
            for (int i = total - 1; i >= start; i--) {
                EtacsLiveData.ToggleEvent ev = r.toggles.get(i);
                if (feed.length() > 0) feed.append('\n');
                feed.append(String.format(Locale.ROOT, "+%.1fs  %s  %s",
                        ev.elapsedMs / 1000.0, ev.pidHex, ev.summary));
            }
            TextView feedView = new TextView(ctx);
            feedView.setText(feed.toString());
            feedView.setTypeface(Typeface.MONOSPACE);
            feedView.setTextSize(11.5f);
            feedView.setTextColor(theme.textPrimary);
            feedView.setPadding(0, dp(ctx, 4), 0, 0);
            togCard.addView(feedView);
            container.addView(togCard, cardLp(ctx, 8));
        }

        // Per-module cards
        for (EtacsLiveData.ModuleBlock m : r.modules) {
            LinearLayout card = makeCard(ctx, theme, theme.surface, theme.border);
            TextView mh = new TextView(ctx);
            String badge = m.status == EtacsLiveData.ModuleStatus.OK ? "OK"
                    : (m.status == EtacsLiveData.ModuleStatus.NO_DATA ? "AWAKE · NO FRESH 21xx"
                    : (m.status == EtacsLiveData.ModuleStatus.SESSION_ERROR ? "SESSION ERR"
                    : (m.status == EtacsLiveData.ModuleStatus.NO_REPLY ? "SILENT" : "SETUP ERR")));
            mh.setText(m.name + " (" + m.txId + " → " + m.rxId + ") · " + badge);
            mh.setTextSize(13.5f);
            mh.setTypeface(Typeface.DEFAULT_BOLD);
            mh.setTextColor(m.status == EtacsLiveData.ModuleStatus.OK ? theme.accent
                    : (m.status == EtacsLiveData.ModuleStatus.SESSION_ERROR ? theme.rust : theme.textPrimary));
            card.addView(mh);

            StringBuilder meta = new StringBuilder();
            if (!m.partNumber.isEmpty()) meta.append("Part ").append(m.partNumber);
            if (!m.softwareId.isEmpty()) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append("SW ").append(m.softwareId);
            }
            if (!m.detail.isEmpty()) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append(m.detail);
            }
            if (meta.length() > 0) {
                TextView mv = new TextView(ctx);
                mv.setText(meta.toString());
                mv.setTextSize(11.5f);
                mv.setTextColor(theme.textSecondary);
                mv.setPadding(0, dp(ctx, 2), 0, 0);
                card.addView(mv);
            }

            for (EtacsLiveData.LivePid p : m.pids) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(ctx, 8), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6));
                if (p.stale) {
                    row.setBackground(theme.borderedPanel(theme.rustBg, theme.rust, dp(ctx, 8), dp(ctx, 1)));
                } else if (p.changed()) {
                    row.setBackground(theme.borderedPanel(theme.amberBg, theme.amberText, dp(ctx, 8), dp(ctx, 1)));
                } else {
                    row.setBackground(theme.borderedPanel(theme.surfaceMuted, theme.border, dp(ctx, 8), dp(ctx, 1)));
                }

                TextView pt = new TextView(ctx);
                String ptStr = p.pidHex + " · " + p.label + " (" + p.byteCount() + " B)";
                if (p.stale) {
                    ptStr += String.format(Locale.ROOT, "  [STALE: %s · last good +%.1fs]",
                            p.staleReason.isEmpty() ? "no reply" : p.staleReason,
                            p.lastFreshElapsedMs / 1000.0);
                }
                pt.setText(ptStr);
                pt.setTextSize(12f);
                pt.setTypeface(Typeface.DEFAULT_BOLD);
                pt.setTextColor(p.stale ? theme.rust : (p.changed() ? theme.amberText : theme.textPrimary));
                row.addView(pt);

                TextView hex = new TextView(ctx);
                hex.setText(p.rawHex);
                hex.setTypeface(Typeface.MONOSPACE);
                hex.setTextSize(11.5f);
                hex.setTextColor(theme.textPrimary);
                hex.setPadding(0, dp(ctx, 2), 0, 0);
                row.addView(hex);

                if (!p.diffSummary.isEmpty()) {
                    TextView diff = new TextView(ctx);
                    diff.setText("Δ " + p.diffSummary + (p.toggleCount > 0 ? ("  (" + p.toggleCount + "×)") : ""));
                    diff.setTypeface(Typeface.MONOSPACE);
                    diff.setTextSize(11f);
                    diff.setTextColor(theme.amberText);
                    diff.setPadding(0, dp(ctx, 2), 0, 0);
                    row.addView(diff);
                }
                card.addView(row, cardLp(ctx, 6));
            }
            container.addView(card, cardLp(ctx, 8));
        }
    }

    private static LinearLayout makeCard(Context ctx, UiTheme theme, int bg, int border) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        card.setBackground(theme.borderedPanel(bg, border, dp(ctx, 12), dp(ctx, 1)));
        return card;
    }

    private static LinearLayout.LayoutParams cardLp(Context ctx, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(ctx, topDp);
        return lp;
    }

    private static Button makeButton(Context ctx, UiTheme theme, String label, int bg, int fg, View.OnClickListener click) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(fg);
        b.setBackground(theme.ripplePanel(bg, dp(ctx, 10)));
        b.setMinimumHeight(dp(ctx, 42));
        b.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
        b.setOnClickListener(click);
        return b;
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
