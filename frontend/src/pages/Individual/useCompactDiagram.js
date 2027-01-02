import { useEffect, useState } from "react";

// Match Bootstrap's md breakpoint. Reflow the SVG instead of scaling its
// labels and touch targets down to the width of a phone.
export default function useCompactDiagram() {
  const [compact, setCompact] = useState(() => window.innerWidth < 768);
  useEffect(() => {
    const resize = () => setCompact(window.innerWidth < 768);
    window.addEventListener("resize", resize);
    return () => window.removeEventListener("resize", resize);
  }, []);
  return compact;
}
