package org.ecocean.servlet;

import javax.servlet.*;
import javax.servlet.http.*;

import java.io.*;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.ecocean.*;
import org.ecocean.scheduled.ScheduledIndividualMerge;
import org.ecocean.security.Collaboration;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.social.SocialDataConflictException;

public class MergeIndividual extends HttpServlet {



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
    	
        PrintWriter out = response.getWriter();
        boolean locked = false;
    	
        response.setContentType("text/html");
        

        String id1 = request.getParameter("id1");
        String id2 = request.getParameter("id2");
        if (id1 == null || id2 == null) {
            String msg =
                "<strong>Error:</strong> Missing two valid individualIDs for MergeIndividual. ";
            if (id1 == null) msg += "<br>Bad id1: " + id1;
            if (id2 == null) msg += "<br>Bad id2: " + id2;
            errorAndClose(msg, response,out);
            return;
        }
        String oldName1;
        String oldName2;
        boolean canMergeAutomatically = false;
        

        Shepherd myShepherd = new Shepherd(request);
        myShepherd.setAction("MergeIndividual.class");
        myShepherd.beginDBTransaction();
        try {
            

            MarkedIndividual mark1 = myShepherd.getMarkedIndividualQuiet(id1);
            MarkedIndividual mark2 = myShepherd.getMarkedIndividualQuiet(id2);
            if (mark1 == null || mark2 == null) {
                String msg =
                    "<strong>Error:</strong> Could not find both individuals in our database. ";
                if (mark1 == null) msg += "<br>could not find individual " + mark1;
                if (mark2 == null) msg += "<br>could not find individual " + mark2;
                errorAndClose(msg, response,out);
                myShepherd.rollbackDBTransaction();
                myShepherd.closeDBTransaction();
                return;
            }
            // encounters without an individual, which join the kept one as part of the merge
            List<Encounter> encounters = new ArrayList<Encounter>();
            List<String> encounterIds = new ArrayList<String>();
            if (request.getParameterValues("encounterId") != null)
                encounterIds.addAll(Arrays.asList(request.getParameterValues("encounterId")));
            if (!encounterIds.isEmpty() && ServletUtilities.denyUnless(mark1.canUserView(
                myShepherd.getUser(request), myShepherd), response, myShepherd))
                return;
            for (String encId : encounterIds) {
                Encounter enc = myShepherd.getEncounter(encId);
                if (enc == null) {
                    myShepherd.rollbackAndClose();
                    errorAndClose("<strong>Error:</strong> Could not find every encounter.",
                        response, out);
                    return;
                }
                if (ServletUtilities.denyUnlessEditable(enc, request, response, myShepherd))
                    return;
                if (enc.hasMarkedIndividual() && !enc.hasMarkedIndividual(mark1) &&
                    !enc.hasMarkedIndividual(mark2)) {
                    myShepherd.rollbackAndClose();
                    refuse("Can't merge: encounter " + encId +
                        " was given to another individual. Go back to the match results and try again.",
                        response, out);
                    return;
                }
                if (!enc.hasMarkedIndividual()) encounters.add(enc);
            }
            oldName1 = mark1.getDisplayName(request,
                myShepherd) + "(" + Util.prettyUUID(mark1.getIndividualID()) + ")";
            oldName2 = mark2.getDisplayName(request,
                myShepherd) + "(" + Util.prettyUUID(mark2.getIndividualID()) + ")";

            String sex = request.getParameter("sex");
            String taxonomyStr = request.getParameter("taxonomy");
            List<String> desiredIncrementalIdArr = new ArrayList<String>();
            List<String> deprecatedIncrementIdsArr = new ArrayList<String>();
            List<String> projIdsArr = new ArrayList<String>();
            List<String> projNamesArr = new ArrayList<String>();
            String desiredIncrementalIds = request.getParameter("desiredIncrementalIds");
            if (desiredIncrementalIds != null) {
                desiredIncrementalIdArr = Arrays.asList(desiredIncrementalIds.split(";"));
            }
            String deprecatedIncrementIds = request.getParameter("deprecatedIncrementIds");
            if (deprecatedIncrementIds != null) {
                deprecatedIncrementIdsArr = Arrays.asList(deprecatedIncrementIds.split(";"));
            }
            String projIds = request.getParameter("projIds");
            String projNames = request.getParameter("projNames");
            if (projIds != null) {
                projIdsArr = Arrays.asList(projIds.split(";"));
            }
            if (projNames != null) {
                projNamesArr = Arrays.asList(projNames.split(";"));
            }
            String throwawayStr = request.getParameter("throwaway");
            boolean throwaway = Util.stringExists(throwawayStr) &&
                !throwawayStr.toLowerCase().equals("false");

            // check for eligibility.. must throw on timer if not able to do right away
            List<String> mark1Users = mark1.getAllAssignedUsers();
            List<String> mark2Users = mark2.getAllAssignedUsers();
            Principal userPrincipal = request.getUserPrincipal();
            String currentUsername = null;
            if (userPrincipal != null) {
                currentUsername = userPrincipal.getName();
            }
            // if we can't determine who is requeting this, no merge
            if (currentUsername != null) {
                // 1. if user is in role admin, they can force the automatic merge. we trust our admins. this also prevents unnecessary database calls.
                // 2. if User has full edit access to every Encounter of both MarkedIndividuals, they are trusted to make this decision automatically
                // if (allUniqueUsers.size()==1&&allUniqueUsers.get(0).equals(currentUsername)) {
                // 3. the encounters joining the merge count the same way, so that their owners get a say too
                if (request.isUserInRole("admin") ||
                    (Collaboration.canUserFullyEditMarkedIndividual(mark1,
                    request) && Collaboration.canUserFullyEditMarkedIndividual(mark2, request) &&
                    encounters.stream().allMatch(enc -> Collaboration.canEditEncounter(enc,
                    request)))) {
                    canMergeAutomatically = true;
                } else {
                    ScheduledIndividualMerge merge = new ScheduledIndividualMerge(mark1, mark2,
                        twoWeeksFromNowLong(), currentUsername);
                    merge.setEncountersToAssign(encounters);
                    myShepherd.storeNewScheduledIndividualMerge(merge);
                    myShepherd.updateDBTransaction();
                }
            }
            if (canMergeAutomatically) {
                for (Encounter enc : encounters) enc.setIndividual(mark1);
                mark1.mergeAndThrowawayIndividual(mark2, currentUsername, myShepherd);
                if (sex != null) mark1.setSex(sex);
                if (taxonomyStr != null) mark1.setTaxonomyString(taxonomyStr);
                boolean incrementalIdAndProjectNameListsAreTheSameSize =
                    deprecatedIncrementIdsArr.size() == desiredIncrementalIdArr.size() &&
                    deprecatedIncrementIdsArr.size() == projNamesArr.size() &&
                    deprecatedIncrementIdsArr.size() == projIdsArr.size() &&
                    desiredIncrementalIdArr.size() == projNamesArr.size() &&
                    projNamesArr.size() == projIdsArr.size();
                if (desiredIncrementalIdArr.size() > 0 &&
                    incrementalIdAndProjectNameListsAreTheSameSize) {
                    for (int i = 0; i < desiredIncrementalIdArr.size(); i++) {
                        if (!deprecatedIncrementIdsArr.get(i).equals("_")) {
                            // there is a deprecated incremental ID that we need to rename and add to both individuals
                            mark1.addName("Merged " + projNamesArr.get(i),
                                deprecatedIncrementIdsArr.get(i));
                            mark1.refreshNamesCache();
                        }
                        if (desiredIncrementalIdArr.get(i).equals("_")) {
                            // Do nothing currently, I think
                        } else {
                            // remove old name
                            mark1.getNames().removeKey(projIdsArr.get(i));
                            mark1.addName(projIdsArr.get(i), desiredIncrementalIdArr.get(i));
                        }
                    }
                } else {
                    System.out.println(
                        "Error! incrementalIdAndProjectNameListsAreTheSameSize was false! ProjectID-related names were not successfully added to marked individual: "
                        + mark1.getIndividualID());
                }
                if (throwaway) myShepherd.getPM().deletePersistent(mark2);
                myShepherd.commitDBTransaction();
                myShepherd.closeDBTransaction();
            } else {
                myShepherd.rollbackDBTransaction();
                myShepherd.closeDBTransaction();
            }
        } catch (SocialDataConflictException conflict) {
            myShepherd.rollbackAndClose();
            refuse(conflict.getMessage(), response, out);
            return;
        } catch (Exception le) {
            le.printStackTrace();
            errorAndClose("An exception occurred. Please contact the admins.", response, out);
            myShepherd.rollbackDBTransaction();
            myShepherd.closeDBTransaction();
            return;
        }
        if (!locked && canMergeAutomatically) {
            out.println("<strong>Success!</strong> I have successfully merged individuals " + id1 +
                " and " + id2 + ".</p>");
            out.close();
            response.setStatus(HttpServletResponse.SC_OK);

            // redirect to the confirm page
            try {
                RequestDispatcher dispatcher = getServletContext().getRequestDispatcher(
                    ("/confirmSubmit.jsp?oldNameA=" + oldName1 + "&oldNameB=" + oldName2 +
                    "&newId=" + id1));
                dispatcher.forward(request, response);
            } catch (IOException ioe) {
                ioe.printStackTrace();
            }
        } else if (!locked) {
            out.println(
                "<strong>Pending:</strong> Participating user have been notified of your request to merge individuals "
                + id1 + " and " + id2 + ".</p>");
            out.close();
            response.setStatus(HttpServletResponse.SC_OK);
        } else {
            errorAndClose(
                "<strong>Failure!</strong> This encounter is currently being modified by another user, or an exception occurred. Please wait a few seconds before trying to modify this encounter again.",
                response,out);
        }
    }

    // the merge page shows this message to the user
    private void refuse(String msg, HttpServletResponse response, PrintWriter out) {
        // plain text, because the message has names people typed in
        response.setContentType("text/plain");
        response.setStatus(HttpServletResponse.SC_CONFLICT);
        out.println(msg);
        out.close();
    }

    private void errorAndClose(String msg, HttpServletResponse response, PrintWriter out) {
        // has to come before close(), which sends the response
        response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        // out.println(ServletUtilities.getHeader(request));
        out.println(msg);
        // out.println("<p><a href=\"http://"+CommonConfiguration.getURLLocation(request)+"/encounters/encounter.jsp?number="+encNum+"\">Return to
        // encounter "+encNum+"</a></p>\n");
        // out.println(ServletUtilities.getFooter(context));
        out.close();
    }

    private long twoWeeksFromNowLong() {
        // i know. this was really the least stupid way.
        final long twoWeeksInMillis = 1209600000;

        return System.currentTimeMillis() + twoWeeksInMillis;
    }
}
