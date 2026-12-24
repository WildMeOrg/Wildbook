package org.ecocean.servlet;

import java.io.IOException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.api.IndividualFiles;

public class IndividualAddFile extends HttpServlet {
    @Override public void doPost(HttpServletRequest request, HttpServletResponse response)
    throws IOException {
        IndividualFiles.upload(request, response);
    }
}
