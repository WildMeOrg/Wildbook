package org.ecocean.export;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import org.ecocean.Annotation;
import org.ecocean.export.MobilePackArchive.Individual;

/** Selects public reference photos without changing the matching vectors or their order. */
final class MobilePackReferences {
    enum View {
        LEFT, RIGHT, UP, DOWN, FRONT, BACK, UNKNOWN;

        private static final Set<String> LABELS = new HashSet<>(Annotation.getAllValidViewpoints());

        static View of(String label) {
            if (!LABELS.contains(label)) return UNKNOWN;
            if (label.endsWith("left")) return LEFT;
            if (label.endsWith("right")) return RIGHT;
            if (label.startsWith("up")) return UP;
            if (label.startsWith("down")) return DOWN;
            if ("front".equals(label)) return FRONT;
            return "back".equals(label) ? BACK : UNKNOWN;
        }
    }

    private final Map<Individual, EnumMap<View, Pool>> animals = new LinkedHashMap<>();
    private final Set<Path> unreadable = new HashSet<>();

    void add(Individual animal, MobilePackPhoto photo) {
        View view = View.of(photo.viewpoint);
        animals.computeIfAbsent(animal, key -> new EnumMap<>(View.class))
            .computeIfAbsent(view, Pool::new).candidates.add(photo);
    }

    Set<Integer> select(String context, Path work, int animalCount) throws Exception {
        Set<Integer> selectedAssets = new HashSet<>();
        int minimum = (animalCount + 9) / 10;
        Map<View, Integer> retained = new EnumMap<>(View.class);
        for (View view : View.values()) {
            if (view == View.UNKNOWN) continue;
            List<Pool> pools = new ArrayList<>();
            for (Map<View, Pool> animal : animals.values())
                if (animal.containsKey(view)) pools.add(animal.get(view));
            // Count each animal once. Defer rare views until an animal needs a fallback.
            if (pools.size() < minimum) continue;
            int usable = 0;
            for (Pool pool : pools) {
                pool.choose(context, work, unreadable);
                if (pool.winner != null) usable++;
            }
            if (usable >= minimum) retained.put(view, usable);
        }
        for (Map.Entry<Individual, EnumMap<View, Pool>> entry : animals.entrySet()) {
            List<Pool> selected = new ArrayList<>();
            for (Pool pool : entry.getValue().values())
                if (retained.containsKey(pool.view) && pool.winner != null) selected.add(pool);
            boolean fallback = selected.isEmpty();
            if (fallback) {
                for (Pool pool : entry.getValue().values()) {
                    pool.choose(context, work, unreadable);
                    if (pool.winner != null) selected.add(pool);
                }
            }
            // The first JPEG is the default match photo. Never compare focus scores across views.
            selected.sort(Comparator.comparing((Pool p) -> !p.winner.preferred)
                .thenComparingInt(p -> -(fallback ? p.candidates.size() : retained.get(p.view)))
                .thenComparing(p -> p.view));
            if (fallback && selected.size() > 1) selected.subList(1, selected.size()).clear();
            for (Pool pool : selected) {
                entry.getKey().photos.add(pool.jpeg);
                selectedAssets.add(pool.winner.assetId);
            }
            for (Pool pool : entry.getValue().values())
                if (pool.jpeg != null && !selected.contains(pool)) Files.delete(pool.jpeg);
        }
        return selectedAssets;
    }

    /** Candidates for one animal and one view. Only the current winner occupies disk space. */
    private static final class Pool {
        final View view;
        final List<MobilePackPhoto> candidates = new ArrayList<>();
        boolean evaluated;
        MobilePackPhoto winner;
        Path jpeg;

        Pool(View view) { this.view = view; }

        private int priority(MobilePackPhoto photo) {
            boolean exact = view == View.UNKNOWN || view.name().equalsIgnoreCase(photo.viewpoint);
            return (exact ? 0 : 2) + (photo.preferred ? 0 : 1);
        }

        void choose(String context, Path work, Set<Path> unreadable) throws Exception {
            if (evaluated) return;
            evaluated = true;
            // A compound view is only a substitute. Prefer starred photos within each group.
            for (int priority = 0; priority < 4 && winner == null; priority++) {
                List<MobilePackPhoto> group = new ArrayList<>();
                for (MobilePackPhoto photo : candidates)
                    if (priority(photo) == priority) group.add(photo);
                if (!group.isEmpty()) compare(group, context, work, unreadable);
            }
        }

        private void compare(List<MobilePackPhoto> group, String context, Path work, Set<Path> unreadable)
            throws Exception {
            Map<MobilePackPhoto, Long> similarity = rank(group);
            int eligible = group.size();
            int compared = 0;
            long cutoff = Long.MAX_VALUE;
            double best = -1;
            for (MobilePackPhoto photo : group) {
                long score = similarity.get(photo);
                int needed = eligible <= 2 ? eligible : (eligible + 1) / 2;
                // Compare both when there are two. At a tie for the last place, let sharpness decide.
                if (compared >= needed && score < cutoff) break;
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                MobilePackPhoto.Crop crop = photo.crop(context, unreadable, eligible > 1);
                if (crop == null) { eligible--; continue; }
                compared++;
                cutoff = score;
                if (crop.sharpness <= best) continue;
                if (jpeg == null) jpeg = Files.createTempFile(work, "ref-", ".jpg");
                try (OutputStream out = Files.newOutputStream(jpeg)) {
                    if (!ImageIO.write(crop.image, "jpg", out))
                        throw new IOException("Could not encode reference photo");
                }
                winner = photo;
                best = crop.sharpness;
            }
        }
    }

    /** Mean cosine to the other annotations, in O(photos * dimensions) time. */
    private static Map<MobilePackPhoto, Long> rank(List<MobilePackPhoto> group) {
        group.sort(Comparator.comparing(p -> p.annotationId));
        Map<MobilePackPhoto, Long> similarity = new HashMap<>();
        if (group.size() <= 2) {
            for (MobilePackPhoto photo : group) similarity.put(photo, 0L);
            return similarity;
        }
        double[] sum = new double[group.get(0).vector.length];
        for (MobilePackPhoto photo : group)
            for (int i = 0; i < sum.length; i++) sum[i] += photo.vector[i] / photo.magnitude;
        for (MobilePackPhoto photo : group) {
            double dot = 0;
            for (int i = 0; i < sum.length; i++) dot += photo.vector[i] * sum[i];
            // Subtract self-similarity and ignore rounding noise in otherwise equal scores.
            double average = (dot / photo.magnitude - 1) / (group.size() - 1);
            similarity.put(photo, Math.round(average * 1e9));
        }
        group.sort(Comparator.comparingLong((MobilePackPhoto p) -> similarity.get(p)).reversed());
        return similarity;
    }
}
