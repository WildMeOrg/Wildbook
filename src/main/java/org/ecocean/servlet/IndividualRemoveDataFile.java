package org.ecocean.servlet;

import java.io.IOException;
import java.net.URLEncoder;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/** Old removal links now open the file list. Only a confirmed, versioned PATCH unlinks a file. */
public class IndividualRemoveDataFile extends HttpServlet {
    @Override public void doGet(HttpServletRequest request, HttpServletResponse response)
    throws IOException {
        String id = request.getParameter("individual");
        if (id == null) { response.setStatus(400); return; }
        response.sendRedirect(request.getContextPath() + "/react/individual?id=" +
            URLEncoder.encode(id, "UTF-8") + "#files");
    }
}
