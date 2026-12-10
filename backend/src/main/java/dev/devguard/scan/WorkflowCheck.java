package dev.devguard.scan;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

final class WorkflowCheck {
    private static final Pattern EXTERNAL = Pattern.compile(
            "[a-zA-Z0-9][a-zA-Z0-9-]*/[a-zA-Z0-9_.-]+(?:/[a-zA-Z0-9_.-]+)*@[^@\\s]+");
    private static final Pattern FULL_SHA = Pattern.compile("[0-9a-fA-F]{40}");

    private WorkflowCheck() {}

    static Result inspect(String text) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(24);
        options.setCodePointLimit(ScanBudget.MAX_FILE_BYTES);
        Object yaml;
        try {
            yaml = new Yaml(new SafeConstructor(options)).load(text);
        } catch (RuntimeException invalid) {
            return new Result(0, false);
        }
        if (!(yaml instanceof Map<?, ?> root) || !(root.get("jobs") instanceof Map<?, ?> jobs) || jobs.isEmpty()) {
            return new Result(0, false);
        }
        int unpinned = 0;
        boolean valid = true;
        for (Object value : jobs.values()) {
            if (!(value instanceof Map<?, ?> job)) {
                valid = false;
                continue;
            }
            int reference = reference(job);
            unpinned += Math.max(0, reference);
            valid &= reference >= 0;
            Object steps = job.get("steps");
            if (steps == null) {
                valid &= job.containsKey("uses");
                continue;
            }
            if (!(steps instanceof List<?> list)) {
                valid = false;
                continue;
            }
            for (Object step : list) {
                reference = step instanceof Map<?, ?> mapping ? reference(mapping) : -1;
                unpinned += Math.max(0, reference);
                valid &= reference >= 0;
            }
        }
        return new Result(unpinned, valid);
    }

    private static int reference(Map<?, ?> mapping) {
        if (!mapping.containsKey("uses")) {
            return 0;
        }
        if (!(mapping.get("uses") instanceof String uses)) {
            return -1;
        }
        if (uses.startsWith("./") || uses.startsWith("docker://")) {
            return 0;
        }
        if (uses.length() > 1024 || !EXTERNAL.matcher(uses).matches()) {
            return -1;
        }
        return FULL_SHA.matcher(uses.substring(uses.lastIndexOf('@') + 1)).matches() ? 0 : 1;
    }

    record Result(int unpinned, boolean valid) {}
}
