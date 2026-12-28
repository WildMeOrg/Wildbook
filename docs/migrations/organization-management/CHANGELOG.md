# React Organization Management

Site administrators can open **Administer → Organization Management** from
either header. The editor is at `/react/admin/organizations`. The site
administrator role must apply to the current Wildbook database. The
organization administrator role by itself does not grant access.

## Membership changes

Choose an organization to browse, sort or filter its direct members. To add
a member, search by username or name, select an account, and review the
change. An exact username appears first. Create a new organization with an
initial member, or remove a member using the action beside their account.
The editor identifies organization administrators and explains how access
can change before you confirm. It warns if the member to be removed is the
only organization administrator in the loaded list of direct members. Site
administrators can still manage membership in that case.

Removing a member keeps their account, records, roles and other memberships
intact. Service accounts remain managed through service keys. OpenSearch
results can reflect the old permissions until the scheduled permissions
update runs. If a save cannot be confirmed, refresh and verify the current
membership before trying again.

## Bookmarks and deployment

Both `/appadmin/editOrg.jsp` and the earlier `/editOrg.jsp` redirect to the
editor. Old links can prefill choices in the current database. Opening a
link, even with `commit` in it, never changes a membership. Confirm the
organization, account and database before saving.

Deploy the Java classes, JSPs, language bundles, React build and updated
`WEB-INF/web.xml` together. Reload the application so Shiro reads the
new rules.

For a customized descriptor, add the following entries in Shiro's
`[urls]` section. The exact membership rule must precede
`/api/v3/organizations/*/**`. Keep the existing `/editOrg.jsp` and
`/appadmin/**` rules requiring a signed-in site administrator.

```ini
/react/admin/organizations/** = authc, roles[admin]
/api/v3/organizations/memberships = anon
```

The exact `anon` rule lets `OrganizationMemberships` handle an
expired session with HTTP 401 in JSON. The handler requires an authenticated
admin session before it reads data or the request body. It returns HTTP 403
for other signed-in users. Background requests do not save the API URL
as the page to visit after login.

On Tomcat installations that add a session ID to the login URL,
a first visit without cookies can return HTTP 400. Reopen the original
bookmark once the browser has a session cookie, or sign in first.

Shiro checks direct visits, including bookmarks and page reloads. React
also checks access during in-app navigation. The membership API verifies
the signed-in administrator on every request. No new database tables,
search indexes or servlet mappings are required.

## Checks after deployment

- Open `/react/admin/organizations` while signed out and verify the
  redirect to login. An organization administrator or regular user
  should be redirected to the access-denied page. A site administrator
  should see the editor and its link in both menus.
- Open a bookmark for a test organization. Confirm it makes no changes.
- Create a test organization with a first member. Add a second member,
  reload and confirm the result. Remove that member and verify the
  original account and its records remain available.
- Check the role warning for an organization administrator, and confirm
  a service account cannot be removed through this editor.
