<%@ page contentType="text/html; charset=UTF-8" import="org.ecocean.api.OrganizationMemberships" %>
<%
    response.setHeader("Cache-Control", "no-store");
    if (!OrganizationMemberships.adminSession(request)) {
        response.sendError(403);
        return;
    }
    response.sendRedirect(OrganizationMemberships.editorUrl(request));
%>
