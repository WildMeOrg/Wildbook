# Wildbook record permissions

## Editing relationships

A relationship appears on two individual profiles. To create, edit or delete
it, a researcher must be able to edit at least one linked encounter on
**each** individual. An approved view-only collaboration or a public encounter
alone does not grant this right. Administrators retain edit rights in an
editable catalog. Both individuals must exist.

The classic handlers check the stored pair before updating or deleting it.
Replacing a partner also requires edit rights on the new pair. Deleting or
moving nonempty notes requires visibility of all linked encounters. Updating
other fields on the same pair preserves the notes.

The handlers check current encounter ownership, collaborations and organization
membership in the database. They lock the relationship while saving so a
concurrent partner change cannot invalidate the check. Older relationships
that contain only individual IDs follow the same rule. Viewing an individual,
social unit memberships and co-occurrence counts are unchanged.

Run `RelationshipCreateEditServletDbTest` and `RelationshipDeleteServletDbTest`
with PostgreSQL Testcontainers to check both handlers and the stored records.
