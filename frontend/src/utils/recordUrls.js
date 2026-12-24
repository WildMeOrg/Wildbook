export const encounterUrl = (id) =>
  id ? `/react/encounter?number=${encodeURIComponent(id)}` : undefined;

export const individualUrl = (id) =>
  id ? `/individuals.jsp?id=${encodeURIComponent(id)}` : undefined;

export const occurrenceUrl = (id) =>
  id ? `/react/occurrence?number=${encodeURIComponent(id)}` : undefined;
