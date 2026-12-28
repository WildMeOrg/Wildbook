<%@ page contentType="text/html; charset=UTF-8" import="java.net.URLEncoder" %>
<%
    String name = request.getParameter("name");
    String query = name == null ? "" : "?name=" + URLEncoder.encode(name, "UTF-8");
    response.sendRedirect(request.getContextPath() + "/react/social-unit" + query);
%>
