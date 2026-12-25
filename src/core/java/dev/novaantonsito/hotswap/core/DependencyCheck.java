package dev.novaantonsito.hotswap.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public final class DependencyCheck {
    private DependencyCheck() {}

    /**
     * Running mods that use {@code id}. Optional users count too: they may already hold objects or
     * classes of the running version, and those would survive the change.
     */
    public static List<InstalledMod> usersOf(String id, Collection<InstalledMod> running) {
        return running.stream()
                .filter(mod -> !mod.id().equals(id))
                .filter(mod -> mod.dependencies().stream()
                        .anyMatch(d -> d.modId().equals(id) && d.kind() != Dependency.Kind.INCOMPATIBLE))
                .toList();
    }

    /** Problems that adding {@code mod} to {@code running} would cause, in both directions. */
    public static List<Reason> problems(InstalledMod mod, Collection<InstalledMod> running) {
        List<Reason> reasons = new ArrayList<>();
        for (Dependency d : mod.dependencies()) {
            InstalledMod other = running.stream().filter(m -> m.id().equals(d.modId())).findFirst().orElse(null);
            boolean matches = other != null && d.accepts().test(other.version());
            switch (d.kind()) {
                case REQUIRED -> {
                    if (other == null) reasons.add(Reason.of("missing_dependency", d.modId()));
                    else if (!matches) reasons.add(Reason.of("dependency_version", other.name(), other.version(), d.range()));
                }
                case OPTIONAL -> {
                    if (other != null && !matches) reasons.add(Reason.of("dependency_version", other.name(), other.version(), d.range()));
                }
                case INCOMPATIBLE -> {
                    if (matches) reasons.add(Reason.of("incompatible", other.name()));
                }
            }
        }
        for (InstalledMod other : running) {
            for (Dependency d : other.dependencies()) {
                if (!d.modId().equals(mod.id())) continue;
                boolean matches = d.accepts().test(mod.version());
                if (d.kind() == Dependency.Kind.INCOMPATIBLE) {
                    if (matches) reasons.add(Reason.of("incompatible", other.name()));
                } else if (!matches) {
                    reasons.add(Reason.of("wrong_for", other.name(), d.range()));
                }
            }
        }
        return reasons;
    }
}
