package org.ecocean.api;

import com.oreilly.servlet.multipart.FilePart;
import com.oreilly.servlet.multipart.MultipartParser;
import com.oreilly.servlet.multipart.ParamPart;
import com.oreilly.servlet.multipart.Part;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.ecocean.CommonConfiguration;
import org.ecocean.MarkedIndividual;
import org.ecocean.User;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;

/** The legacy multipart URL is retained. New attachments live outside the public static tree. */
public final class IndividualFiles {
    private IndividualFiles() {}

    static boolean segment(String value) {
        return value != null && !value.isBlank() && !value.startsWith(".") &&
            value.length() <= 255 && !value.matches("(?s).*[\\\\/:\\p{Cntrl}].*");
    }

    private static Path path(HttpServletRequest request, Shepherd db, String id, String file,
        boolean legacy) throws IOException {
        Path base = CommonConfiguration.getDataDirectory(request.getServletContext(), db.getContext())
            .toPath().toRealPath();
        Path root = base.resolve(legacy ? "individuals" : "WEB-INF/individuals");
        // Never store a client-supplied executable extension in a servlet container.
        String stored = legacy ? file : org.apache.commons.codec.digest.DigestUtils.sha256Hex(file) + ".bin";
        Path target = root.resolve(id).resolve(stored);
        if (!segment(id) || !segment(file) || !target.toFile().getCanonicalFile().toPath().equals(target))
            throw new IllegalArgumentException();
        return target;
    }

    private static boolean readable(MarkedIndividual animal, IndividualAccess access) {
        return animal != null && access.researchDetails(animal) && access.edit(animal);
    }

    private static Path existing(HttpServletRequest request, Shepherd db, String id, String file)
        throws IOException {
        Path target = path(request, db, id, file, false);
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
            target = path(request, db, id, file, true);
        return Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) ? target : null;
    }

    static JSONObject sizes(MarkedIndividual animal, IndividualAccess access) {
        JSONObject sizes = new JSONObject();
        if (animal.getDataFiles() == null || !readable(animal, access)) return sizes;
        for (Object file : animal.getDataFiles()) {
            if (!(file instanceof String)) continue;
            try {
                Path path = existing(access.request, access.db, animal.getId(), (String)file);
                if (path != null) sizes.put((String)file, Files.size(path));
            } catch (IOException | RuntimeException missing) {
                // A missing or unsafe historical file must not prevent loading the profile.
            }
        }
        return sizes;
    }

    static void download(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "private, no-store");
        if (request.getUserPrincipal() == null) { response.setStatus(401); return; }
        String id = request.getParameter("id");
        String file = request.getParameter("name");
        if (!segment(id) || !segment(file)) { response.setStatus(400); return; }
        Shepherd db = new Shepherd(ServletUtilities.getContext(request));
        db.setAction("IndividualFiles.download");
        Path target;
        try {
            db.beginDBTransaction();
            MarkedIndividual animal = db.getMarkedIndividual(id);
            if (!readable(animal, new IndividualAccess(request, db, db.getUser(request)))) {
                response.setStatus(403);
                return;
            }
            if (animal.getDataFiles() == null || !animal.getDataFiles().contains(file)) {
                response.setStatus(404);
                return;
            }
            target = existing(request, db, id, file);
            if (target == null) {
                response.setStatus(404);
                return;
            }
        } finally {
            db.rollbackAndClose();
        }
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Content-Disposition",
            "attachment; filename*=UTF-8''" + URLEncoder.encode(file, "UTF-8").replace("+", "%20"));
        response.setContentType("application/octet-stream");
        Files.copy(target, response.getOutputStream());
    }

    static void install(Path incoming, Path target) throws IOException {
        if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            Path archive = target.resolveSibling(UUID.randomUUID() + "-" + target.getFileName());
            Files.move(target, archive);
        }
        Files.move(incoming, target);
    }

    public static void upload(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "private, no-store");
        response.setContentType("application/json");
        // Unlike a JSON PATCH, an ordinary cross-site form can submit multipart data.
        if (!"XMLHttpRequest".equals(request.getHeader("X-Requested-With")) ||
            !request.isUserInRole("researcher")) {
            response.setStatus(403);
            return;
        }
        String context = ServletUtilities.getContext(request);
        long limit = Math.min(Integer.MAX_VALUE,
            CommonConfiguration.getMaxMediaSizeInMegabytes(context) * 1048576L);
        if (request.getContentLengthLong() < 0 || request.getContentLengthLong() > limit) {
            response.setStatus(413);
            return;
        }
        Shepherd db = null;
        Path created = null;
        try {
            MultipartParser parts = new MultipartParser(request, (int)limit, true, true, "UTF-8");
            String id = null;
            String version = null;
            Part part;
            while ((part = parts.readNextPart()) != null && part.isParam()) {
                String value = ((ParamPart)part).getStringValue();
                if ("individual".equals(part.getName())) id = value;
                if ("version".equals(part.getName())) version = value;
            }
            if (!segment(id) || version == null || part == null || !part.isFile() ||
                !"file".equals(part.getName())) throw new IllegalArgumentException();
            FilePart file = (FilePart)part;
            String name = file.getFileName();
            if (!segment(name)) throw new IllegalArgumentException();

            // Check permission before allocating storage. Release the connection
            // entirely while a researcher streams a file over a slow network.
            long revision = Long.parseLong(version);
            db = new Shepherd(context);
            db.setAction("IndividualFiles.preflight");
            db.beginDBTransaction();
            if (checkUpload(request, response, db, id, name, revision) == null) return;
            Path target = path(request, db, id, name, false);
            db.rollbackAndClose();
            db = null;
            Files.createDirectories(target.getParent());
            created = Files.createTempFile(target.getParent(), "upload-", ".bin");
            try (OutputStream out = Files.newOutputStream(created, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                if (file.writeTo(out) <= 0 || parts.readNextPart() != null)
                    throw new IllegalArgumentException();
            }
            db = new Shepherd(context);
            db.setAction("IndividualFiles.upload");
            db.beginDBTransaction();
            RecordDetail.lock(db, IndividualDetail.LOCK, id);
            // Attachments append to the freshly locked record. A concurrent
            // comment or a different filename cannot be overwritten by this write.
            MarkedIndividual animal = checkUpload(request, response, db, id, name, null);
            if (animal == null) return;
            if (!target.equals(path(request, db, id, name, false))) throw new IllegalArgumentException();
            // There is no active reference under this name. Keep a previously
            // unlinked private copy; historical public files remain untouched.
            install(created, target);
            created = target;
            animal.addDataFile(name);
            animal.addComments(RecordDetail.history(db.getUser(request), "Added data file"));
            if (!db.commitDBTransactionWithStatus()) { response.setStatus(500); return; }
            created = null;
            response.getWriter().write(RecordDetail.status(200).toString());
        } catch (FileAlreadyExistsException duplicate) {
            response.setStatus(409);
            response.getWriter().write(new JSONObject().put("error", "duplicateFile").toString());
        } catch (IllegalArgumentException invalid) {
            response.setStatus(400);
        } finally {
            try {
                if (created != null) Files.deleteIfExists(created);
            } finally {
                if (db != null) db.rollbackAndClose();
            }
        }
    }

    private static MarkedIndividual checkUpload(HttpServletRequest request, HttpServletResponse response,
        Shepherd db, String id, String name, Long revision) throws IOException {
        User user = db.getUser(request);
        MarkedIndividual animal = db.getMarkedIndividual(id);
        if (animal != null) db.getPM().refresh(animal);
        if (!RecordDetail.catalogEditable(request, db, user) ||
            !readable(animal, new IndividualAccess(request, db, user))) {
            response.setStatus(403);
            return null;
        }
        if (revision != null && animal.getVersion() != revision) { response.setStatus(409); return null; }
        if (animal.getDataFiles() != null && animal.getDataFiles().contains(name))
            throw new FileAlreadyExistsException(name);
        return animal;
    }
}
