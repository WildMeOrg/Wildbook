<%@ page contentType="text/plain; charset=UTF-8" language="java" trimDirectiveWhitespaces="true"
         import="java.net.URLEncoder,java.nio.charset.StandardCharsets" %><%
// the classic match results page is retired: saved links to it are sent on to the React
// match results page. only taskId and projectIdPrefix carry over; nothing is rendered here
String taskId = request.getParameter("taskId");
if ((taskId == null) || taskId.trim().isEmpty()) {
    response.sendError(HttpServletResponse.SC_BAD_REQUEST, "taskId is required");
    return;
}
String url = request.getContextPath() + "/react/match-results?taskId=" +
    URLEncoder.encode(taskId.trim(), StandardCharsets.UTF_8);
String projectIdPrefix = request.getParameter("projectIdPrefix");
if ((projectIdPrefix != null) && !projectIdPrefix.isEmpty())
    url += "&projectIdPrefix=" + URLEncoder.encode(projectIdPrefix, StandardCharsets.UTF_8);
response.sendRedirect(url);
%>
