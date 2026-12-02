package prism.api.settings;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * One column a {@link Section#columns columns} setting can show: its name (the saved value), its
 * heading, the group it's listed under when adding columns, and sample cells for the example rows.
 * Cells may use {@code §} colour codes.
 */
public final class ColumnOption {
    private final String label, heading, group, warning;
    private final List<String> samples;

    private ColumnOption(String label, String heading, String group, List<String> samples, String warning) {
        this.label = label;
        this.heading = heading;
        this.group = group;
        this.samples = samples;
        this.warning = warning;
    }

    /** {@code samples}: what the column shows for each example player (three are shown). */
    public static ColumnOption of(String label, String heading, String group, String... samples) {
        if (label == null || label.isEmpty()) throw new IllegalArgumentException("label is empty");
        return new ColumnOption(label, heading == null ? label : heading, group == null ? "" : group,
                Collections.unmodifiableList(Arrays.asList(samples.clone())), "");
    }

    /** A copy that asks the player to confirm {@code warning} before it's added (e.g. it costs extra requests). */
    public ColumnOption warn(String warning) {
        return new ColumnOption(label, heading, group, samples, warning == null ? "" : warning);
    }

    public String label() { return label; }

    public String heading() { return heading; }

    public String group() { return group; }

    public List<String> samples() { return samples; }

    /** "" unless adding it needs a confirmation. */
    public String warning() { return warning; }
}
