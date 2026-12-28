package app.asx.adaptercheck;

import java.util.*;

/**
 * Curated, reversible one-tap ETACS coding presets (recipes) validated against EtacsCatalog.
 * Presets only stage edits in the editor — they never transmit directly to the car.
 */
final class EtacsPresets {
    static final class Step {
        final String fieldName;
        final int targetCode;

        Step(String fieldName, int targetCode) {
            this.fieldName = fieldName;
            this.targetCode = targetCode;
        }
    }

    static final class Preset {
        final EtacsCatalog.Bank bank;
        final String title;
        final String description;
        final List<Step> steps;

        Preset(EtacsCatalog.Bank bank, String title, String description, Step... steps) {
            this.bank = bank;
            this.title = title;
            this.description = description;
            this.steps = Collections.unmodifiableList(Arrays.asList(steps));
        }

        String previewSteps() {
            StringBuilder sb = new StringBuilder();
            for (Step s : steps) {
                EtacsCatalog.Field f = EtacsCatalog.findField(bank, s.fieldName);
                String val = f == null ? String.valueOf(s.targetCode) : f.labelFor(s.targetCode);
                if (sb.length() > 0) sb.append('\n');
                sb.append("• ").append(s.fieldName).append(" → ").append(val);
            }
            return sb.toString();
        }
    }

    static final class ApplyResult {
        final int changed;
        final int alreadyMatching;
        final List<String> skipped;

        ApplyResult(int changed, int alreadyMatching, List<String> skipped) {
            this.changed = changed;
            this.alreadyMatching = alreadyMatching;
            this.skipped = Collections.unmodifiableList(skipped);
        }

        String summary() {
            StringBuilder sb = new StringBuilder();
            if (changed > 0) {
                sb.append("Staged ").append(changed)
                  .append(changed == 1 ? " setting." : " settings.");
            } else if (alreadyMatching > 0) {
                sb.append("Already matches this preset.");
            } else {
                sb.append("No applicable settings were changed.");
            }
            if (!skipped.isEmpty()) {
                sb.append(" Skipped ").append(skipped.size()).append(" unavailable in Variant.");
            }
            return sb.toString();
        }
    }

    static final List<Preset> ALL = Collections.unmodifiableList(Arrays.asList(
            // --- Custom presets (instant 3B B2 write, no reboot) ---
            new Preset(
                    EtacsCatalog.Bank.CUSTOM,
                    "Disable Auto-Fold Mirrors (Winter Safe)",
                    "Stops automatic mirror folding on lock/unlock while keeping the cabin mirror switch working (verified on 2012 ASX).",
                    new Step("Auto fold mirror", 0)
            ),
            new Preset(
                    EtacsCatalog.Bank.CUSTOM,
                    "Restore Keyless Auto-Fold Mirrors",
                    "Restores factory automatic mirror fold/unfold on keyless lock and unlock.",
                    new Step("Auto fold mirror", 3)
            ),
            new Preset(
                    EtacsCatalog.Bank.CUSTOM,
                    "Comfort Flasher + Welcome & Coming-Home Lights",
                    "Enables 3-blink lane-change flasher, 30 s coming-home headlamps, and parking-lamp welcome light.",
                    new Step("Comfort flasher", 1),
                    new Step("Coming home light", 2),
                    new Step("Welcome light", 1)
            ),
            new Preset(
                    EtacsCatalog.Bank.CUSTOM,
                    "Driver-Door-First Unlock Security",
                    "First unlock press opens only the driver door; second press unlocks all doors.",
                    new Step("Door unlock mode", 1)
            ),
            new Preset(
                    EtacsCatalog.Bank.CUSTOM,
                    "All-Doors Unlock Convenience",
                    "First unlock press unlocks all doors immediately.",
                    new Step("Door unlock mode", 0)
            ),
            new Preset(
                    EtacsCatalog.Bank.CUSTOM,
                    "Auto Door Lock by Speed + Unlock on Key Off",
                    "Locks doors automatically when driving (with relock) and unlocks when ignition turns to Lock.",
                    new Step("Auto door lock by vehicle speed", 1),
                    new Step("Auto door unlock", 3)
            ),
            new Preset(
                    EtacsCatalog.Bank.CUSTOM,
                    "Quiet Lock / Unlock (No Horn or Buzzer)",
                    "Silences keyless horn chirp and answer-back buzzer while keeping hazard flashes.",
                    new Step("Horn chirp by keyless", 0),
                    new Step("Buzzer answer back", 0)
            ),
            new Preset(
                    EtacsCatalog.Bank.CUSTOM,
                    "Extended Power Window & Room Lamp Timers",
                    "Keeps power windows active for 180 s after ignition off and interior room lamp on for 30 s.",
                    new Step("Power window key off timer", 2),
                    new Step("Room lamp delay timer with door", 3)
            ),

            // --- Variant presets (3B B0 write, requires backups & ETACS reboot) ---
            new Preset(
                    EtacsCatalog.Bank.VARIANT,
                    "Unlock Welcome & Coming-Home Light Options",
                    "Enables Custom-bank tuning for Coming Home and Welcome lights in Variant coding.",
                    new Step("Coming home light customize", 2),
                    new Step("Welcome light customize", 2)
            ),
            new Preset(
                    EtacsCatalog.Bank.VARIANT,
                    "Unlock Auto Door Lock/Unlock Capability",
                    "Enables crash + speed auto door lock and unlocks Custom door-unlock options.",
                    new Step("Auto door lock/unlock", 2),
                    new Step("Door unlock by IG lock customize", 1),
                    new Step("Door Unlock Mode Customize", 1)
            ),
            new Preset(
                    EtacsCatalog.Bank.VARIANT,
                    "Unlock Comfort Flasher & Comfort Washer",
                    "Enables Comfort Flasher and Intelligent/Comfort Washer options for Custom tuning.",
                    new Step("Comfort flasher type", 2),
                    new Step("Inteligent/Comfort washer custom", 2)
            ),
            new Preset(
                    EtacsCatalog.Bank.VARIANT,
                    "Enable Multi-Mode Remote & Deadlock Customize",
                    "Enables remote double-press multi-mode window/mirror control and deadlock button customization.",
                    new Step("Multi mode RKE", 1),
                    new Step("Dead Lock Operation Customize", 1)
            )
    ));

    private EtacsPresets() {}

    static List<Preset> forBank(EtacsCatalog.Bank bank) {
        List<Preset> out = new ArrayList<>();
        for (Preset p : ALL) {
            if (p.bank == bank) out.add(p);
        }
        return out;
    }

    /**
     * Stages a preset onto targetBytes in-place. For Custom presets, fields whose current value
     * is 0x0F (Cannot select) are skipped safely rather than forcing an unsupported option.
     */
    static ApplyResult apply(Preset preset, byte[] targetBytes) {
        int changed = 0;
        int already = 0;
        List<String> skipped = new ArrayList<>();
        if (preset == null || targetBytes == null) {
            return new ApplyResult(0, 0, skipped);
        }
        for (Step step : preset.steps) {
            EtacsCatalog.Field field = EtacsCatalog.findField(preset.bank, step.fieldName);
            if (field == null || !field.fits(targetBytes)) {
                skipped.add(step.fieldName);
                continue;
            }
            int current = field.readCode(targetBytes);
            if (field.isUnavailable(current)) {
                skipped.add(step.fieldName);
                continue;
            }
            if (current == step.targetCode) {
                already++;
            } else {
                field.writeCode(targetBytes, step.targetCode);
                changed++;
            }
        }
        return new ApplyResult(changed, already, skipped);
    }
}
