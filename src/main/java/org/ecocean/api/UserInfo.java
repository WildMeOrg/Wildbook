package org.ecocean.api;

import java.io.IOException;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.ServletException;

import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.User;
import org.json.JSONObject;

public class UserInfo extends ApiBase {
    // for polling we do a simple HEAD response
    protected void doHead(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        String context = ServletUtilities.getContext(request);
        Shepherd myShepherd = new Shepherd(context);

        myShepherd.setAction("api.UserInfo.HEAD");
        myShepherd.beginDBTransaction();
        try {
            User currentUser = myShepherd.getUser(request);
            if (currentUser == null) {
                response.setStatus(401);
                // response.setHeader("Content-Type", "application/json");
                // response.getWriter().write("{\"success\": false}");
                return;
            }
            response.setStatus(200);
            response.setHeader("X-User-Id", currentUser.getId());
            // TODO: evaluate if other header information (notifications, login time) should be set here
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            myShepherd.rollbackDBTransaction();
            myShepherd.closeDBTransaction();
        }
    }

    protected void doGet(HttpServletRequest request, HttpServletResponse response)
    throws ServletException, IOException {
        String context = ServletUtilities.getContext(request);
        Shepherd myShepherd = new Shepherd(context);

        myShepherd.setAction("api.UserInfo.GET");
        try {
            myShepherd.beginDBTransaction();
            writeUser(request, response, myShepherd);
        } finally {
            myShepherd.rollbackAndClose();
        }
    }

    private void writeUser(HttpServletRequest request, HttpServletResponse response, Shepherd myShepherd)
        throws IOException {

        User currentUser = myShepherd.getUser(request);
        if (currentUser == null) {
            response.setStatus(401);
            response.setHeader("Content-Type", "application/json");
            response.getWriter().write("{\"success\": false}");
            return;
        }
        boolean hideEmail = !currentUser.isAdmin(myShepherd);
        JSONObject results = null;
        String arg = request.getPathInfo();
        if ((arg == null) || arg.equals("/")) { // current user (no guid)
            results = currentUser.infoJSONObject(myShepherd, true, false);
            // The roles array can contain grants from more than one Wildbook context.
            results.put("canManageOrganizations",
                OrganizationMemberships.canManage(request, myShepherd, currentUser));
            response.setHeader("Cache-Control", "no-store");
        } else {
            User otherUser = myShepherd.getUserByUUID(arg.substring(1));
            if (otherUser == null) {
                response.setStatus(404);
                response.setHeader("Content-Type", "application/json");
                response.getWriter().write("{\"success\": false}");
                return;
            } else if (otherUser.getId().equals(currentUser.getId())) {
                results = currentUser.infoJSONObject(myShepherd, true, false);
            } else {
                results = otherUser.infoJSONObject(myShepherd, false, hideEmail);
            }
        }
        response.setStatus(200);
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Content-Type", "application/json");
        response.getWriter().write(results.toString());
    }
}
