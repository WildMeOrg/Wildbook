package org.ecocean.servlet;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.ServletConfig;
import javax.servlet.ServletException;
import org.ecocean.Annotation;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.grid.EncounterLite;
import org.ecocean.grid.GridManager;
import org.ecocean.grid.GridManagerFactory;
import org.ecocean.ia.MLService;
import org.ecocean.ia.Task;
import org.ecocean.identity.IBEISIA;
import org.ecocean.Keyword;
import org.ecocean.media.*;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.SuperSpot;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 *
 * This servlet allows the user to upload an extracted, processed patterning file that corresponds to a previously uploaded set of spots. This file is
 * then used for visualization of the extracted pattern and visualizations of potentially matched spots.
 * @author jholmber
 *
 */
public class SubmitSpotsAndImage extends HttpServlet {
    public void init(ServletConfig config)
    throws ServletException {
        super.init(config);
    }

    public void doGet(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        doPost(request, response);
    }

    public void doPost(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        String context = ServletUtilities.getContext(request);
        Shepherd myShepherd = new Shepherd(context);

        myShepherd.setAction("SubmitSpotsAndImage.class");

        myShepherd.beginDBTransaction();
        
        try{
	        JSONObject json = ServletUtilities.jsonFromHttpServletRequest(request);
	        int maId = json.optInt("mediaAssetId", -1);
	        if (maId < 0) {
	            throw new IOException("invalid mediaAssetId");
	        }
	        String encId = json.optString("encId", null);
	        if (encId == null) {
	            throw new IOException("invalid encId");
	        }
	        Encounter enc = myShepherd.getEncounter(encId);
	        if (ServletUtilities.denyUnlessEditable(enc, request, response, myShepherd))
	            return;
	        if (enc == null) {
	            throw new IOException("invalid encId");
	        }
	        boolean rightSide = json.optBoolean("rightSide", false);
	        ArrayList<SuperSpot> spots = parseSpots(json.optJSONArray("spots"));
	        if (spots == null) {
	            throw new IOException("invalid spots");
	        }
	        ArrayList<SuperSpot> refSpots = parseSpots(json.optJSONArray("refSpots"));
	        if (refSpots == null) {
	            throw new IOException("invalid refSpots");
	        }
	        AssetStore store = AssetStore.getDefault(myShepherd);
	        // this should put it in the same old (pre-MediaAsset) location to maintain url pattern
	
	        // setup data dir
	        String rootWebappPath = getServletContext().getRealPath("/");
	        File webappsDir = new File(rootWebappPath).getParentFile();
	        File shepherdDataDir = new File(webappsDir,
	            CommonConfiguration.getDataDirectoryName(context));
	        // if(!shepherdDataDir.exists()){shepherdDataDir.mkdirs();}
	        // File encountersDir=new File(shepherdDataDir.getAbsolutePath()+"/encounters");
	        // if(!encountersDir.exists()){encountersDir.mkdirs();}
	        String thisEncDirString = Encounter.dir(shepherdDataDir, encId);
	        File thisEncounterDir = new File(thisEncDirString);
	        if (!thisEncounterDir.exists()) {
	            thisEncounterDir.mkdirs();
	            System.out.println("I am making the encDir: " + thisEncDirString);
	        }
	        // now persist
	        JSONObject params = store.createParameters(new File("encounters/" +
	            Encounter.subdir(encId) + "/extract" + (rightSide ? "Right" : "") + encId + ".jpg"));
	        System.out.println("====> params = " + params);
	        MediaAsset crMa = store.create(params);
	        crMa.copyInBase64(json.optString("imageData", null));
	        crMa.addLabel("_spot" + (rightSide ? "Right" : "")); // we are sticking with "legacy" '_spot' for left
	        // crMa.setParentId(maId);
	        crMa.addDerivationMethod("spotTool", json.optJSONObject("imageToolValues"));
	        // ma.updateMinimalMetadata();
	
	        Keyword crKeyword = myShepherd.getOrCreateKeyword("CR Image");
	        String crParentId = request.getParameter("dataCollectionEventID");
	        // crMa.addDerivationMethod("crParentId", crParentId);
	        // crMa.addLabel("CR");
	        crMa.addKeyword(crKeyword);
	        crMa.updateMinimalMetadata();
	        crMa.setDetectionStatus(IBEISIA.STATUS_COMPLETE);
	        // the WBIA registration poller registers the image under its own uuid
	        // (WildbookIAM.registerImageIfMissing), so acmId == uuid by
	        // construction; it must be set for the annotation to be eligible
	        crMa.setAcmId(crMa.getUUID());
	        System.out.println("    + updated made media asset");
	        MediaAssetFactory.save(crMa, myShepherd);
	        System.out.println("    + saved media asset " + crMa.toString());
	        myShepherd.updateDBTransaction();
	        System.out.println("    + updated transaction, about to make children");
	        crMa.updateStandardChildren(myShepherd);
	        crMa.updateMetadata();
	        System.out.println("    + updated children for asset " + crMa.toString() +
	            "; hasFamily = " + crMa.hasFamily(myShepherd));
	        String speciesString = enc.getTaxonomyString();
	        // Bidirectional linkage (mirrors MlServiceProcessor): Feature.annotation
	        // is the OWNING side of Annotation.features (mapped-by "annotation"), so
	        // it must be set explicitly -- otherwise the join row depends on
	        // DataNucleus relationship management and a reloaded annotation can come
	        // back featureless (null bbox/mediaAsset -> never WBIA-registrable).
	        Feature unity = crMa.generateUnityFeature(); // also sets Feature.asset
	        Annotation ann = new Annotation(speciesString, unity);
	        unity.setAnnotation(ann);
	        ann.setMatchAgainst(true);
	        // acmId is required for match candidacy: the OpenSearch indexer
	        // (matchAgainst && acmId != null) and Annotation.getMatchingSetQuery
	        // (exists: acmId) both filter on it. Assign it here in the request
	        // transaction rather than trusting a WBIA round-trip to write it back;
	        // the registration poller force-registers WBIA under this same id, so
	        // no post-hoc remap is needed. Mirrors the v2 convention
	        // (MlServiceProcessor, api-v3 manual annotation): the annotation's own
	        // id.
	        ann.setAcmId(ann.getId());
	        // Hand WBIA registration to the DB-backed polling worker
	        // (StartupWildbook.startWbiaRegistrationPollingThread): durable retry
	        // state that survives restarts. The previous fire-and-forget thread
	        // captured JDO objects owned by this request's PM, which closes before
	        // the WBIA round-trip returns, so its acmId write-back was silently
	        // lost.
	        ann.setWbiaRegistered(Boolean.FALSE);
	        ann.setWbiaRegisterAttempts(0);
	        String iaClass = "unknown";
	        // WB-1841: only these species are currently matchable via spot maps
	        if (speciesString != null && speciesString.equals("Rhincodon typus")) {
	            iaClass = "whaleshark";
	        } else if (speciesString != null && speciesString.equals("Stegostoma tigrinum")) {
	            iaClass = "leopard_shark";
	        } else if (speciesString != null && speciesString.equals("Scyliorhinus stellaris")) {
	            iaClass = "nursehoundsharkCR";
	        } else if (speciesString != null && speciesString.equals("Carcharias taurus")) {
	            iaClass = "shark";
	        } else if (speciesString != null && speciesString.equals("Notorynchus cepedianus")) {
	            iaClass = "sevengill_shark";
	        }
	        ann.setIAClass(iaClass);
	        if (rightSide) { ann.setViewpoint("right"); } else { ann.setViewpoint("left"); }
	        enc.addAnnotation(ann);
	        System.out.println("    + made annotation " + ann.toString());


	        myShepherd.getPM().makePersistent(unity);
	        myShepherd.getPM().makePersistent(ann);
	        System.out.println("    + saved annotation");
	        // Queue background embedding extraction (mirrors
	        // Annotation.createFromApi): without an Embedding row the React New
	        // Match dialog hides vector algorithms entirely (NewMatchStore
	        // shouldHideVectorAlgorithms), so the spot crop could never be offered
	        // a MiewID vector match. The Task is persisted in this transaction but
	        // the queue file is written only after the commit below succeeds, so
	        // the queue consumer cannot race the uncommitted annotation row (the
	        // createFromApi TODO notes exactly that race).
	        Task embTask = null;
	        if (speciesString != null) {
	            embTask = new Task();
	            embTask.addObject(ann);
	            // extraction only: without this, MLService.processQueueJob's
	            // completion callback runs IA.intakeAnnotations and silently
	            // launches an identification job for every spot submission
	            embTask.setParameters("skipIdent", true);
	            embTask.setStatusDetailsAddLog("SubmitSpotsAndImage embedding extraction on " +
	                ann);
	            myShepherd.getPM().makePersistent(embTask);
	        } else {
	            System.out.println(
	                "[WARNING] SubmitSpotsAndImage: null taxonomy on encounter " + encId +
	                "; skipping embedding extraction for " + ann.getId() +
	                " (it will never be offered vector matching)");
	        }
	
	        if (rightSide) {
	            enc.setRightSpots(spots);
	            enc.setRightReferenceSpots(refSpots);
	        } else {
	            enc.setSpots(spots);
	            enc.setLeftReferenceSpots(refSpots);
	        }
	        // Build the lite snapshot while the encounter is still managed, then
	        // update the in-memory match graph AFTER the DB commit so a failed commit
	        // can't leave the graph inconsistent with the DB and the startup rebuild
	        // can't overwrite it with pre-commit state. (#1608)
	        GridManager gm = GridManagerFactory.getGridManager();
	        EncounterLite updatedLite = new EncounterLite(enc);

	        // Only add to the match graph once the spots are confirmed committed, so
	        // a swallowed commit failure can't leave a phantom candidate. (#1608)
	        boolean committed = myShepherd.commitDBTransactionWithStatus();
	        if (committed && (embTask != null)) {
	            // PM is still open here (reads only ids); see comment at embTask
	            // creation for why this waits until after the commit
	            try {
	                new MLService().initiateRequest(ann, speciesString, embTask);
	                System.out.println("    + queued embedding extraction task " + embTask.getId());
	            } catch (IOException ex) {
	                // non-fatal for the annotation: appadmin/catchUpEmbeddings.jsp
	                // sweeps candidates with no embedding, so a lost queue write is
	                // recoverable. But mark the task terminal so it does not sit
	                // in "waiting to queue" forever.
	                System.out.println(
	                    "[ERROR] SubmitSpotsAndImage embedding extraction queue failed on " + ann +
	                    ": " + ex);
	                ex.printStackTrace();
	                // safe to mark terminal: FileQueue.publish() only renames the
	                // message visible to the consumer as its final non-throwing
	                // step, so an exception here means the job was never enqueued
	                try {
	                    myShepherd.beginDBTransaction();
	                    embTask.setStatus("error");
	                    embTask.setStatusDetailsAddError("UNKNOWN", "queue publish failed: " + ex);
	                    embTask.setCompletionDateInMilliseconds();
	                    if (!myShepherd.commitDBTransactionWithStatus()) {
	                        System.out.println(
	                            "[ERROR] SubmitSpotsAndImage failed to commit error status on task "
	                            + embTask.getId());
	                    }
	                } catch (Exception ex2) {
	                    System.out.println(
	                        "[ERROR] SubmitSpotsAndImage could not mark task " + embTask.getId() +
	                        " as error: " + ex2);
	                    if (myShepherd.isDBTransactionActive()) myShepherd.rollbackDBTransaction();
	                }
	            }
	        }
	        myShepherd.closeDBTransaction();
	        if (committed) {
	            gm.addMatchGraphEntry(encId, updatedLite);
	        }
	
	        JSONObject rtn = new JSONObject("{\"success\": true}");
	        rtn.put("spotAssetId", crMa.getId());
	        rtn.put("spotAssetUrl", crMa.webURL());
	        response.setContentType("text/plain");
	        PrintWriter out = response.getWriter();
	        out.println(rtn.toString());
	        out.close();
        }
        catch(Exception e) {
        	e.printStackTrace();
        }
        finally {
        	myShepherd.rollbackAndClose();
        }
    }

    private ArrayList<SuperSpot> parseSpots(JSONArray arr) {
        try {
            if ((arr == null) || (arr.length() < 1)) return null;
            ArrayList<SuperSpot> spots = new ArrayList<SuperSpot>();
            for (int i = 0; i < arr.length(); i++) {
                JSONArray pt = arr.optJSONArray(i);
                if (pt == null) throw new RuntimeException("parseSpots() invalid point at i=" + i);
                if (pt.length() != 2)
                    throw new RuntimeException("parseSpots() invalid point length=" + pt.length() +
                            " at i=" + i);
                Double x = pt.optDouble(0);
                Double y = pt.optDouble(1);
                if ((x == null) || (y == null))
                    throw new RuntimeException("parseSpots() invalid point (" + x + "," + y +
                            ") at i=" + i);
                spots.add(new SuperSpot(x, y, -1.0));
            }
            return spots;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }
}
