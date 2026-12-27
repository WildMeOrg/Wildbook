package org.ecocean.api;

import java.io.IOException;

import javax.servlet.http.HttpServletRequest;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONObject;

import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.media.AssetStore;
import org.ecocean.media.LocalAssetStore;
import org.ecocean.media.MediaAsset;
import org.ecocean.resumableupload.UploadPaths;
import org.ecocean.resumableupload.UploadServlet;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.Util;

public class UploadedFiles {
    public static List<File> findFiles(HttpServletRequest request, String submissionId)
    throws IOException {
        return findFiles(request, submissionId, null);
    }

    public static List<File> findFiles(HttpServletRequest request, String submissionId,
        Set<String> filenames)
    throws IOException {
        List<File> files = new ArrayList<File>();

        if (!Util.isUUID(submissionId)) {
            System.out.println("WARNING: valid submissionId required; no files possible");
            return files;
        }
        File uploadDir = getUploadDir(request, submissionId);
        System.out.println("findFiles() uploadDir=" + uploadDir);
        if (!uploadDir.exists())
            throw new IOException("uploadDir [" + uploadDir + "] for submissionId=" + submissionId +
                    " does not exist");
        if (filenames == null) {
            filenames = new HashSet<String>();
            for (File f : uploadDir.listFiles()) {
                filenames.add(f.getName());
            }
        }
        if (filenames.size() < 1) return files;
        for (String fname : filenames) {
            // these names arrive from an API payload and the resulting File becomes a MediaAsset,
            // so a traversing name would disclose an arbitrary readable file
            if (!UploadPaths.isSingleComponentName(fname))
                throw new IOException("invalid filename: " + fname);
            File file = UploadPaths.resolveWithin(uploadDir, fname);
            if (file == null) throw new IOException("invalid filename: " + fname);
            if (!file.exists()) throw new IOException(file + " does not exist in uploadDir");
            files.add(file);
        }
        System.out.println("findFiles(): files=" + files);
        return files;
    }

    public static File getFile(String subdir, String filename)
    throws IOException {
        File dir = getUploadDir(subdir);

        if (dir == null) throw new IOException("invalid subdirectory: " + subdir);
        // startsWith(".") alone let "existingChild/../../secret" through
        if (!UploadPaths.isSingleComponentName(filename))
            throw new IOException("invalid filename: " + filename);
        File file = UploadPaths.resolveWithin(dir, filename);
        if (file == null) throw new IOException("invalid filename: " + filename);
        System.out.println("[DEBUG] UploadedFiles.getFile() looking for " + file);
        if (!file.exists())
            throw new IOException("file does not exist: " + subdir + "/" + filename);
        return file;
    }

    // this default behavior WILL CREATE the dir if it does not exist
    // use skipCreation=true below, otherwise
    public static File getUploadDir(HttpServletRequest request, String submissionId)
    throws IOException {
        return getUploadDir(request, submissionId, false);
    }

    public static File getUploadDir(HttpServletRequest request, String submissionId,
        boolean skipCreation)
    throws IOException {
        Map<String, String> values = new HashMap<String, String>();

        values.put("submissionId", submissionId);
        values.put("skipCreation", Boolean.toString(skipCreation));
        return new File(UploadServlet.getUploadDir(request, values));
    }

    // note: this is a lite version: it does not create the dir, it only returns the path it should be at
    // see getUploadDir() above for full-featured version. (this is loosely based on UploadServlet.getUploadDir())
    public static File getUploadDir(String subdir) {
        if (!Util.isUUID(subdir)) return null;
        File uploadRoot = new File(CommonConfiguration.getUploadTmpDir("context0"));
        try {
            // the UUID cannot traverse, but this directory is the trusted base for getFile(), so
            // confirm it really sits under the configured root before anything is read from it
            return UploadPaths.resolveDirWithin(uploadRoot,
                UploadPaths.ANONYMOUS_SUBMISSION_PREFIX + subdir);
        } catch (java.io.IOException ex) {
            System.out.println("UploadedFiles.getUploadDir could not resolve " + subdir + ": " + ex);
            return null;
        }
    }

/*
    private Map<File, MediaAsset> makeMediaAssets(String encounterId, List<File> files,
        Shepherd myShepherd)
    throws ApiException {
        Map<File, MediaAsset> results = new HashMap<File, MediaAsset>();
        AssetStore astore = AssetStore.getDefault(myShepherd);

        for (File file : files) {
            if (!AssetStore.isValidImage(file)) {
                System.out.println("BaseObject.makeMediaAssets() failed isValidImage() on " + file);
                results.put(file, null);
                continue;
            }
            String sanitizedItemName = ServletUtilities.cleanFileName(file.getName());
            JSONObject sp = astore.createParameters(new File(Encounter.subdir(encounterId) +
                File.separator + sanitizedItemName));
            sp.put("userFilename", file.getName());
            System.out.println("makeMediaAssets(): file=" + file + " => " + sp);
            MediaAsset ma = new MediaAsset(astore, sp);
            ma.addLabel("_original");
            try {
                ma.copyIn(file);
                ma.validateSourceImage();
                ma.updateMetadata();
                results.put(file, ma);
            } catch (IOException ioe) {
                System.out.println("BaseObject.makeMediaAssets() failed on " + file + ": " + ioe);
                ioe.printStackTrace();
                results.put(file, null);
            }
        }
        return results;
    }
 */
    public static MediaAsset makeMediaAsset(File file, Shepherd myShepherd)
    throws ApiException {
        return makeMediaAsset(Util.generateUUID(), file, myShepherd);
    }

    // note: this sets auto-indexing false on the MediaAsset, so alter after if desired
    public static MediaAsset makeMediaAsset(String dirId, File file, Shepherd myShepherd)
    throws ApiException {
        JSONObject error = new JSONObject();

        error.put("code", ApiException.ERROR_RETURN_CODE_INVALID);
        error.put("filename", file.getName());
        AssetStore astore = AssetStore.getDefault(myShepherd);
        if (!AssetStore.isValidImage(file)) {
            System.out.println("UploadedFiles.makeMediaAsset() failed isValidImage() on " + file);
            throw new ApiException(file.getName() + " is not a valid image file, or is over " +
                    (AssetStore.MAX_IMAGE_PIXELS / 1_000_000) + " megapixels", error);
        }
        String sanitizedItemName = ServletUtilities.cleanFileName(file.getName());
        JSONObject sp = astore.createParameters(new File(Encounter.subdir(dirId) + File.separator +
            sanitizedItemName));
        sp.put("userFilename", file.getName());
        System.out.println("UploadedFiles.makeMediaAsset(): file=" + file + " => " + sp);
        MediaAsset ma = new MediaAsset(astore, sp);
        ma.setSkipAutoIndexing(true);
        ma.addLabel("_original");
        boolean valid = false;
        try {
            ma.copyIn(file);
            // Fast path for LocalAssetStore (the default bulk-import
            // store): we already decoded and validated the source file
            // above via AssetStore.isValidImage(file). copyIn is a
            // byte-for-byte local file copy, so the destination will
            // decode the same way — skip the redundant full
            // ImageReader.read(0) inside validateSourceImage(). On a
            // 200-row import this cut the createMediaAssets phase by
            // ~50% (the second decode is the dominant per-asset cost).
            // For non-LOCAL stores (S3, etc.) the byte-for-byte
            // invariant does NOT hold, so keep the existing
            // validateSourceImage() readback there.
            if (astore instanceof LocalAssetStore) {
                ma.setIsValidImageForIA(true);
                valid = true;
            } else {
                valid = ma.validateSourceImage();
            }
            ma.updateMetadata();
        } catch (IOException ioe) {
            System.out.println("UploadedFiles.makeMediaAsset() failed on " + file + ": " + ioe);
            ioe.printStackTrace();
            error.put("code", ApiException.ERROR_RETURN_CODE_UNKNOWN);
            throw new ApiException(file.getName() + " MediaAsset creation threw: " + ioe);
        }
        if (!valid)
            throw new ApiException(file.getName() +
                    " MediaAsset creation failed validateSourceImage()");
        return ma;
    }
}
