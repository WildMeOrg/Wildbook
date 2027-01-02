package org.ecocean.servlet;

import com.oreilly.servlet.multipart.FilePart;
import com.oreilly.servlet.multipart.MultipartParser;
import com.oreilly.servlet.multipart.ParamPart;
import com.oreilly.servlet.multipart.Part;

import org.ecocean.CommonConfiguration;
import org.ecocean.MarkedIndividual;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.SuperSpot;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.ServletConfig;
import javax.servlet.ServletException;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;

// import javax.jdo.*;
// import com.poet.jdo.*;

public class IndividualAddFile extends HttpServlet {
    static SuperSpot tempSuperSpot;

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
        // set up our Shepherd
        String context = "context0";

        context = ServletUtilities.getContext(request);
        Shepherd myShepherd = new Shepherd(context);
        myShepherd.setAction("IndividualAddFile.class");

        // setup data dir
        String rootWebappPath = getServletContext().getRealPath("/");
        File webappsDir = new File(rootWebappPath).getParentFile();
        File shepherdDataDir = new File(webappsDir,
            CommonConfiguration.getDataDirectoryName(context));
        // if(!shepherdDataDir.exists()){shepherdDataDir.mkdirs();}
        File individualsDir = new File(shepherdDataDir.getAbsolutePath() + "/individuals");
        if (!individualsDir.exists()) { individualsDir.mkdirs(); }
        // set up for response
        response.setContentType("text/html");
        PrintWriter out = response.getWriter();
        boolean locked = false;
        String fileName = "None";
        String individualName = "None";

        try {
            MultipartParser mp = new MultipartParser(request,
                (CommonConfiguration.getMaxMediaSizeInMegabytes(context) * 1048576));
            Part part;
            while ((part = mp.readNextPart()) != null) {
                String name = part.getName();
                if (part.isParam()) {
                    // it's a parameter part
                    ParamPart paramPart = (ParamPart)part;
                    String value = paramPart.getStringValue();
                    // determine which variable to assign the param to
                    if (name.equals("individual")) {
                        individualName = value;
                    }
                }
                if (part.isFile()) {
                    FilePart filePart = (FilePart)part;
                    fileName = ServletUtilities.cleanFileName(filePart.getFileName());
                    if (fileName != null) {
                        // File individualsDir = new File(getServletContext().getRealPath(("/" +
                        // CommonConfiguration.getMarkedIndividualDirectory())));
                        /*if (!individualsDir.exists()) {
                           individualsDir.mkdirs();
                           }*/

                        myShepherd.beginDBTransaction();
                        MarkedIndividual target = myShepherd.getMarkedIndividual(individualName);
                        if (ServletUtilities.denyUnless((target != null) &&
                            ServletUtilities.isUserAuthorizedForIndividual(target, request,
                            myShepherd), response, myShepherd))
                            return;
                        myShepherd.rollbackDBTransaction();
                        File thisSharkDir = new File(individualsDir.getAbsolutePath() + "/" +
                            individualName);
                        if (!(thisSharkDir.exists())) {
                            thisSharkDir.mkdirs();
                        }
                        long file_size = filePart.writeTo(new File(thisSharkDir, fileName)
                            );
                    }
                }
            }
            myShepherd.beginDBTransaction();
            if (myShepherd.isMarkedIndividual(individualName)) {
                MarkedIndividual add2shark = myShepherd.getMarkedIndividual(individualName);
                if (ServletUtilities.denyUnlessEditable(add2shark, request, response, myShepherd))
                    return;

                try {
                    add2shark.addDataFile(fileName);
                    add2shark.addComments("<p><em>" + request.getRemoteUser() + " on " +
                        (new java.util.Date()).toString() + "</em><br>" + "Submitted new file: " +
                        fileName + ".</p>");
                } catch (Exception le) {
                    locked = true;
                    myShepherd.rollbackDBTransaction();
                }
                if (!locked) {
                    myShepherd.commitDBTransaction();
                    // out.println(ServletUtilities.getHeader(request));
                    response.setStatus(HttpServletResponse.SC_OK);
                    out.println(
                        "<strong>Success:</strong> I have successfully uploaded your data file.");
                    // out.println("<p><a href=\""+request.getScheme()+"://" + CommonConfiguration.getURLLocation(request) +
                    // "/individuals.jsp?number=" + individualName + "\">Return to " + individualName + "</a></p>\n");
                    // out.println(ServletUtilities.getFooter(context));
                    // String message="A new data file named "+fileName+" has been added to "+request.getParameter("individual")+".";
                } else {
                    // out.println(ServletUtilities.getHeader(request));
                    out.println(
                        "<strong>Failure:</strong> I failed to add your file. This record is currently being modified by another user. Please try to add the file again in a few seconds.");
                    // out.println("<p><a href=\""+request.getScheme()+"://" + CommonConfiguration.getURLLocation(request) +
                    // "/individuals.jsp?number=" + individualName + "\">Return to " + individualName + "</a></p>\n");
                    // out.println(ServletUtilities.getFooter(context));
                }
            } else {
                myShepherd.rollbackDBTransaction();
                // out.println(ServletUtilities.getHeader(request));
                out.println(
                    "<strong>Error:</strong> I was unable to upload your file. I cannot find the record that you intended it for in the database.");
                // out.println(ServletUtilities.getFooter(context));
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            }
        } catch (IOException lEx) {
            lEx.printStackTrace();
            // out.println(ServletUtilities.getHeader(request));
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            out.println("<strong>Error:</strong> I was unable to upload your file.");
            // out.println(ServletUtilities.getFooter(context));
        }
        out.close();
        myShepherd.closeDBTransaction();
    }
}
