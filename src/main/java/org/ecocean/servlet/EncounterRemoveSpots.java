package org.ecocean.servlet;

import java.io.IOException;
import java.io.PrintWriter;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.ServletConfig;
import javax.servlet.ServletException;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.grid.EncounterLite;
import org.ecocean.grid.GridManager;
import org.ecocean.grid.GridManagerFactory;
import org.ecocean.shepherd.core.Shepherd;

public class EncounterRemoveSpots extends HttpServlet {
    public void init(ServletConfig config)
    throws ServletException {
        super.init(config);
    }

    public void doGet(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        doPost(request, response);
    }

    private void setDateLastModified(Encounter enc) {
        String strOutputDateTime = ServletUtilities.getDate();

        enc.setDWCDateLastModified(strOutputDateTime);
    }

    public void doPost(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        String context = "context0";

        context = ServletUtilities.getContext(request);
        Shepherd myShepherd = new Shepherd(context);
        myShepherd.setAction("EncounterRemoveSpots.class");
        // set up for response
        response.setContentType("text/html");
        PrintWriter out = response.getWriter();
        boolean locked = false;
        boolean isOwner = true;
        GridManager gm = GridManagerFactory.getGridManager();
        // Refuse spot removal while the match graph is rebuilding from the DB
        // (only happens for ~15 min after a restart on spot-matching installs).
        // A concurrent removal during the rebuild could be overwritten by the
        // rebuild's stale read and resurrect the deleted spots. (#1608)
        if (CommonConfiguration.useSpotPatternRecognition(context) &&
            !GridManager.isMatchGraphReady()) {
            myShepherd.closeDBTransaction(); // PM opened in ctor; no tx begun yet
            out.println(ServletUtilities.getHeader(request));
            out.println(
                "<strong>Please wait:</strong> the match graph is rebuilding. Please try removing spot data again in a few minutes.");
            out.println(ServletUtilities.getFooter(context));
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            out.close();
            return;
        }
        // ConcurrentHashMap<String,EncounterLite> chm= gm.getMatchGraph();
        /*
           if(request.getParameter("number")!=null){
            myShepherd.beginDBTransaction();
            if(myShepherd.isEncounter(request.getParameter("number"))) {
              Encounter verifyMyOwner=myShepherd.getEncounter(request.getParameter("number"));
              String locCode=verifyMyOwner.getLocationCode();

              //check if the encounter is assigned
                 if((verifyMyOwner.getSubmitterID()!=null)&&(request.getRemoteUser()!=null)&&(verifyMyOwner.getSubmitterID().equals(request.getRemoteUser()))){
                isOwner=true;
              }

              //if the encounter is assigned to this user, they have permissions for it...or if they're a manager else
                 if((request.isUserInRole("admin"))){
                isOwner=true;
              }
              //if they have general location code permissions for the encounter's location code else if(request.isUserInRole(locCode)){isOwner=true;}
            }
            myShepherd.rollbackDBTransaction();
           }
         */
        if (request.getParameter("number") != null) {
            String side = "left";
            myShepherd.beginDBTransaction();

            boolean assigned = false;

            try {
                Encounter despotMe = myShepherd.getEncounter(request.getParameter("number"));
                if (ServletUtilities.denyUnlessEditable(despotMe, request, response, myShepherd))
                    return;
                if (despotMe.getIndividualID() == null) {
                    if ((request.getParameter("rightSide") != null) &&
                        (request.getParameter("rightSide").equals("true"))) {
                        despotMe.removeRightSpots();
                        despotMe.removeRightSpotMediaAssets(myShepherd);
                        // despotMe.hasRightSpotImage = false;
                        despotMe.rightSpotImageFileName = null;
                        side = "right";
                        despotMe.addComments("<p><em>" + request.getRemoteUser() + " on " +
                            (new java.util.Date()).toString() + "</em><br>Removed " + side +
                            "-side spot data.</p>");
                        // despotMe.setNumRightSpots(0);
                    } else if ((request.getParameter("rightSide") != null) &&
                        (request.getParameter("rightSide").equals("false"))) {
                        despotMe.removeSpots();
                        despotMe.removeLeftSpotMediaAssets(myShepherd);
                        // despotMe.hasSpotImage = false;
                        despotMe.spotImageFileName = null;
                        despotMe.addComments("<p><em>" + request.getRemoteUser() + " on " +
                            (new java.util.Date()).toString() + "</em><br>Removed " + side +
                            "-side spot data.</p>");
                        // despotMe.setNumLeftSpots(0);
                    }
                    // Build the lite snapshot while the encounter is still managed,
                    // then update the in-memory match graph AFTER the DB commit so
                    // (a) a failed commit can't leave the graph inconsistent with the
                    // DB and (b) the startup rebuild's DB read can't overwrite this
                    // change with pre-commit (still-spotted) state. (#1608)
                    boolean stillHasSpots =
                        ((despotMe.getSpots() != null) && (despotMe.getSpots().size() > 0)) ||
                        ((despotMe.getRightSpots() != null) &&
                        (despotMe.getRightSpots().size() > 0));
                    EncounterLite updatedLite = stillHasSpots ? new EncounterLite(despotMe) : null;
                    // Only touch the match graph once the DB change is confirmed
                    // committed, so a swallowed commit failure can't leave the graph
                    // inconsistent with the DB. (#1608)
                    if (myShepherd.commitDBTransactionWithStatus()) {
                        if (stillHasSpots) {
                            gm.addMatchGraphEntry(request.getParameter("number"), updatedLite);
                        } else {
                            // fully de-spotted: drop it from the candidate set entirely
                            gm.removeMatchGraphEntry(request.getParameter("number"));
                        }
                    }
                } else {
                    locked = true;
                    myShepherd.rollbackDBTransaction();
                    assigned = true;
                }
            } catch (Exception le) {
                locked = true;
                le.printStackTrace();
                myShepherd.rollbackDBTransaction();
            } finally {
                myShepherd.closeDBTransaction();
            }
            out.println(ServletUtilities.getHeader(request));
            if (!locked) {
                out.println("<strong>Success:</strong> I have removed spot data for encounter " +
                    request.getParameter("number") + ".");
                out.println("<p><a href=\"http://" + CommonConfiguration.getURLLocation(request) +
                    "/encounters/encounter.jsp?number=" + request.getParameter("number") +
                    "\">Return to encounter #" + request.getParameter("number") + "</a></p>\n");
                String message = "The spot-matching data for encounter " +
                    request.getParameter("number") + " was removed.";
                ServletUtilities.informInterestedParties(request, request.getParameter("number"),
                    message, context);
                response.setStatus(HttpServletResponse.SC_OK);
            } else {
                if (assigned) {
                    out.println(
                        "<strong>Failure:</strong> I was NOT able to remove the spot data because the encounter has been assigned to a marked individual. Please try to remove the spot data again after removing the encounter from the individual if appropriate.");
                    out.println("<p><a href=\"http://" +
                        CommonConfiguration.getURLLocation(request) +
                        "/encounters/encounter.jsp?number=" + request.getParameter("number") +
                        "\">Return to encounter #" + request.getParameter("number") + "</a></p>\n");
                } else {
                    out.println(
                        "<strong>Failure:</strong> I was NOT able to remove the spot data because another user is currently modifying this encounter, or you did not specify a side to remove spot data from. Please try to remove the spot data again in a few seconds.");
                    out.println("<p><a href=\"http://" +
                        CommonConfiguration.getURLLocation(request) +
                        "/encounters/encounter.jsp?number=" + request.getParameter("number") +
                        "\">Return to encounter #" + request.getParameter("number") + "</a></p>\n");
                }
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            }
            out.println(ServletUtilities.getFooter(context));
        } else {
            out.println(ServletUtilities.getHeader(request));
            out.println(
                "<strong>Error:</strong> I don't have enough information to complete your request.");
            out.println("<p><a href=\"http://" + CommonConfiguration.getURLLocation(request) +
                "/encounters/encounter.jsp?number=" + request.getParameter("number") +
                "\">Return to encounter #" + request.getParameter("number") + "</a></p>\n");
            out.println(ServletUtilities.getFooter(context));
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        }
        out.close();
    }
}
