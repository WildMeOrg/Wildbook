export const encounterUrl = (id) =>
  id ? `/react/encounter?number=${encodeURIComponent(id)}` : undefined;

export const individualUrl = (id) =>
  id ? `/individuals.jsp?id=${encodeURIComponent(id)}` : undefined;

export const occurrenceUrl = (id) =>
  id ? `/occurrence.jsp?number=${encodeURIComponent(id)}` : undefined;
