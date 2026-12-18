package org.ecocean.servlet.importer;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The bulk imports running on this server right now. Their ImportTasks must not be deleted: the
 * import still writes to the task, and the task is what refuses a second import of the same upload.
 *
 * Kept in memory rather than read from the task's status, because an import cut off by a server
 * restart leaves its task "processing" for good, and that task must stay deletable.
 */
public final class RunningImports {
    private static final Set<Mark> RUNNING = ConcurrentHashMap.newKeySet();

    private RunningImports() {}

    /** One running import. Its owner calls finish() however the import ends; repeats do nothing. */
    public static final class Mark {
        private final String context;
        private final String id;

        private Mark(String context, String id) {
            this.context = context;
            this.id = id;
        }

        public void finish() {
            RUNNING.remove(this);
        }
    }

    /** A delete was refused because the import is still running. */
    public static class StillRunningException extends IOException {
        public StillRunningException(String id) {
            super("ImportTask " + id + " is still importing; it can be deleted once the import ends");
        }
    }

    /** Call before the import's task is saved, so no delete can see the task without the mark. */
    public static Mark start(String context, String id) {
        Mark mark = new Mark(context, id.trim());

        RUNNING.add(mark);
        return mark;
    }

    /**
     * Call before loading the task to delete: if the import is not running, everything it saved is
     * committed and the task loaded next has it. The id is trimmed as Shepherd.getImportTask does.
     */
    public static boolean isRunning(String context, String id) {
        if (id == null) return false;
        String wanted = id.trim();
        for (Mark mark : RUNNING) {
            if (mark.id.equals(wanted) && java.util.Objects.equals(mark.context, context)) return true;
        }
        return false;
    }
}
