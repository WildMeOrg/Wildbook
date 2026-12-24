<%@ page contentType="text/html; charset=UTF-8" import="java.net.URLEncoder" %>
<%
    String parameter = request.getParameter("id") == null ? "number" : "id";
    String value = request.getParameter(parameter);
    String query = value == null ? "" : "?" + parameter + "=" + URLEncoder.encode(value.trim(), "UTF-8");
    if (value != null && "dynamicproperty".equals(request.getParameter("edit")) &&
        request.getParameter("name") != null) {
        query += "&edit=dynamicproperty&name=" + URLEncoder.encode(request.getParameter("name"), "UTF-8");
    }
    response.sendRedirect(request.getContextPath() + "/react/individual" + query);
%>
