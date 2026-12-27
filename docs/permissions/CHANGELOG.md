# Wildbook record permissions

## Editing relationships

A relationship appears on two individual profiles. To create, edit or delete
it, a researcher must be able to edit at least one linked encounter on
**each** individual through ownership, an edit collaboration or organization
administrator rights. View-only collaborations, public visibility and
location roles alone do not grant individual edit rights. Administrators
retain edit rights in an editable catalog. Both individuals must exist.

The classic handlers check the stored pair before updating or deleting it.
Replacing a partner also requires edit rights on the new pair. Deleting or
moving nonempty notes requires visibility of all linked encounters. Updating
other fields on the same pair preserves the notes.

The handlers check current encounter ownership, collaborations and organization
membership in the database. Before writing, they lock the relationship and
reload its partner references and notes. A normal JDO refresh skips those
fields and can return old values after another server changes a record.
Older relationships that contain only individual IDs follow the same rule.
Viewing an individual, social unit memberships and co-occurrence counts are
unchanged.

Run `RelationshipCreateEditServletDbTest` and `RelationshipDeleteServletDbTest`
with PostgreSQL Testcontainers to check both handlers and the stored records.
