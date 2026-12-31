package org.ecocean.servlet;

import org.ecocean.*;
import org.ecocean.shepherd.core.Shepherd;

// import com.oreilly.servlet.multipart.FilePart;
// import com.oreilly.servlet.multipart.MultipartParser;
// import com.oreilly.servlet.multipart.ParamPart;
// import com.oreilly.servlet.multipart.Part;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.ServletConfig;
import javax.servlet.ServletException;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
// import java.util.ArrayList;
// import java.util.Properties;

public class UserResetPassword extends HttpServlet {
    static final long LINK_LIFETIME_MILLIS = 24L * 60 * 60 * 1000;
    // new at every start, so a restart also ends the links sent before it
    private static final String SECRET = ServletUtilities.getSalt().toHex();

    // depends on the stored password and salt; a reset replaces both, which ends earlier links
    static String resetCode(User user, String time) {
        return ServletUtilities.hashAndSaltPassword(SECRET + user.getUUID() + user.getPassword() +
                time, user.getSalt());
    }

    // the emailed link carries the time it was made; it stops working after a day
    static boolean linkStillValid(String time, long now) {
        try {
            long made = Long.parseLong(time);
            return made <= now && now - made <= LINK_LIFETIME_MILLIS;
        } catch (NumberFormatException e) {
            return false;
        }
    }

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
        String context = "context0";
        // context=ServletUtilities.getContext(request);

        // set up the user directory
        // setup data dir
        String rootWebappPath = getServletContext().getRealPath("/");
        File webappsDir = new File(rootWebappPath).getParentFile();
        File shepherdDataDir = new File(webappsDir,
            CommonConfiguration.getDataDirectoryName(context));

        if (!shepherdDataDir.exists()) { shepherdDataDir.mkdirs(); }
        // File usersDir=new File(shepherdDataDir.getAbsolutePath()+"/users");
        // if(!usersDir.exists()){usersDir.mkdirs();}

        // set up for response
        response.setContentType("text/html");
        PrintWriter out = response.getWriter();
        // boolean createThisUser = false;
        // String addedRoles="";
        // create a new Role from an encounter
        if ((request.getParameter("username") != null) &&
            (!request.getParameter("username").trim().equals("")) &&
            (((request.getParameter("password") != null) &&
            (!request.getParameter("password").trim().equals("")) &&
            (request.getParameter("password2") != null) &&
            (!request.getParameter("password2").trim().equals(""))))) {
            Shepherd myShepherd = new Shepherd(context);
            myShepherd.setAction("UserResetPassword.class");
            try {
                String username = request.getParameter("username").trim();
                String password = "";
                password = request.getParameter("password").trim();
                String password2 = "";
                password2 = request.getParameter("password2").trim();
                if ((password.equals(password2))) {
                    myShepherd.beginDBTransaction();
                    if (myShepherd.getUser(username) != null) {
                        User myUser = myShepherd.getUser(username);

                        // OK, now check OTP, time, and username hash for validity
                        String OTP = request.getParameter("OTP");
                        String time = request.getParameter("time");
                        String matchingOtpString = resetCode(myUser, time);
                        // log it
                        // about to compare
                        // System.out.println("OTP is: "+OTP);
                        // System.out.println("matchOTP is: "+matchingOtpString);
                        if (matchingOtpString.equals(OTP) &&
                            linkStillValid(time, System.currentTimeMillis())) {
                            // set the new password
                            String salt = ServletUtilities.getSalt().toHex();
                            myUser.setPassword(ServletUtilities.hashAndSaltPassword(password2,
                                salt));
                            myUser.setSalt(salt);
                            myShepherd.commitDBTransaction();

                            // output success statement
                            out.println(ServletUtilities.getHeader(request));

                            out.println("<strong>Success:</strong> Password successfully reset.");

                            out.println("<p><a href=\"" + request.getScheme() + "://" +
                                CommonConfiguration.getURLLocation(request) + "/react/login" +
                                "\">Return to login page" + "</a></p>\n");
                            out.println(ServletUtilities.getFooter(context));
                        } else {
                            // bad params
                            // output failure statement
                            out.println(ServletUtilities.getHeader(request));
                            out.println(
                                "<strong>Failure:</strong> Password was NOT successfully reset. URL parameters could not be validated.");
                            out.println("<p><a href=\"" + request.getScheme() + "://" +
                                CommonConfiguration.getURLLocation(request) +
                                "\">Return to homepage" + "</a></p>\n");
                            out.println(ServletUtilities.getFooter(context));
                            myShepherd.rollbackDBTransaction();
                        }
                    } else {
                        // no user
                        // output failure statement
                        out.println(ServletUtilities.getHeader(request));
                        out.println(
                            "<strong>Failure:</strong> Password was NOT successfully reset. URL parameters could not be validated.");
                        out.println("<p><a href=\"" + request.getScheme() + "://" +
                            CommonConfiguration.getURLLocation(request) + "\">Return to homepage" +
                            "</a></p>\n");
                        out.println(ServletUtilities.getFooter(context));
                        myShepherd.rollbackDBTransaction();
                    }
                    myShepherd.closeDBTransaction();
                } else {
                    // output failure statement
                    out.println(ServletUtilities.getHeader(request));
                    out.println(
                        "<strong>Failure:</strong> Password was NOT successfully reset. Your passwords did not match.");
                    out.println("<p><a href=\"" + request.getScheme() + "://" +
                        CommonConfiguration.getURLLocation(request) + "\">Return to homepage" +
                        "</a></p>\n");
                    out.println(ServletUtilities.getFooter(context));
                }
            } catch (Exception e) {
                e.printStackTrace();
                myShepherd.rollbackDBTransaction();
            } finally { myShepherd.closeDBTransaction(); }
        } else {
            // output failure statement
            out.println(ServletUtilities.getHeader(request));
            out.println(
                "<strong>Failure:</strong> User was NOT successfully created. I did not have all of the information I needed.");
            out.println("<p><a href=\"" + request.getScheme() + "://" +
                CommonConfiguration.getURLLocation(request) +
                "/appadmin/users.jsp?context=context0" + "\">Return to User Administration" +
                "</a></p>\n");
            out.println(ServletUtilities.getFooter(context));
        }
        out.close();
    }
}
