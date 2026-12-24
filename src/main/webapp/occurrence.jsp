<%@ page contentType="text/html; charset=UTF-8" import="java.net.URLEncoder" %>
<%
    String number = request.getParameter("number");
    String query = number == null ? "" : "?number=" + URLEncoder.encode(number.trim(), "UTF-8");
    response.sendRedirect(request.getContextPath() + "/react/occurrence" + query);
%>
