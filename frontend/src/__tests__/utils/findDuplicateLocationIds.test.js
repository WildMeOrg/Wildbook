import findDuplicateLocationIds from "../../utils/findDuplicateLocationIds";

const node = (id, name, locationID = []) => ({ id, name, locationID });
const tree = (...locationID) => ({ description: "test tree", locationID });

describe("findDuplicateLocationIds", () => {
  test("returns no duplicates when every nested id is unique", () => {
    expect(
      findDuplicateLocationIds(
        tree(node("1", "One", [node("1a", "One A")]), node("2", "Two")),
      ),
    ).toEqual({ duplicates: [], malformedCount: 0 });
  });

  test("returns no duplicates for an empty list", () => {
    expect(findDuplicateLocationIds(tree())).toEqual({
      duplicates: [],
      malformedCount: 0,
    });
  });

  test("lists every occurrence at any depth, in tree order", () => {
    const result = findDuplicateLocationIds(
      tree(
        node("1", "One", [
          node("1a", "First", [node("deep", "Deep first")]),
          node("1b", "Unique"),
        ]),
        node("2", "Two", [node("2a", "Two A", [node("1a", "Second")])]),
        node("1a", "Third"),
        node("deep", "Deep second"),
      ),
    );
    expect(result).toEqual({
      duplicates: [
        { id: "1a", names: ["First", "Second", "Third"] },
        { id: "deep", names: ["Deep first", "Deep second"] },
      ],
      malformedCount: 0,
    });
  });

  test("finds an id repeated by its own child", () => {
    expect(
      findDuplicateLocationIds(tree(node("1", "Parent", [node("1", "Child")])))
        .duplicates,
    ).toEqual([{ id: "1", names: ["Parent", "Child"] }]);
  });

  test("includes the root when it has an id", () => {
    expect(
      findDuplicateLocationIds({
        id: "all",
        name: "Root",
        locationID: [node("all", "Child")],
      }).duplicates,
    ).toEqual([{ id: "all", names: ["Root", "Child"] }]);
  });

  test("compares ids as exact text", () => {
    expect(
      findDuplicateLocationIds(
        tree(
          node("1a", "Lower"),
          node("1A", "Upper"),
          node("1a ", "Trailing space"),
          node(0, "Number zero"),
          node("0", "Text zero"),
          node("00", "Two zeros"),
          node("07", "Leading zero"),
          node(7, "Seven"),
        ),
      ),
    ).toEqual({
      duplicates: [{ id: "0", names: ["Number zero", "Text zero"] }],
      malformedCount: 0,
    });
  });

  test("keeps every occurrence when names repeat", () => {
    expect(
      findDuplicateLocationIds(
        tree(
          node("1a", "Same"),
          node("1a", "Same"),
          node("1a", "Same"),
          node("2", "Same"),
        ),
      ).duplicates,
    ).toEqual([{ id: "1a", names: ["Same", "Same", "Same"] }]);
  });

  test("handles ids that are also object property names", () => {
    expect(
      findDuplicateLocationIds(
        tree(
          node("__proto__", "A"),
          node("__proto__", "B"),
          node("constructor", "C"),
        ),
      ).duplicates,
    ).toEqual([{ id: "__proto__", names: ["A", "B"] }]);
  });

  test("keeps the place of an occurrence without a name", () => {
    expect(
      findDuplicateLocationIds(
        tree({ id: "1a" }, node("1a", "Second"), node("1a", null)),
      ).duplicates,
    ).toEqual([{ id: "1a", names: ["", "Second", ""] }]);
  });

  test.each([
    ["missing", {}],
    ["null", { id: null }],
    ["empty", { id: "" }],
    ["blank", { id: "  " }],
  ])("accepts entries whose id is %s", (_, group) => {
    expect(
      findDuplicateLocationIds({
        ...group,
        locationID: [
          { ...group, name: "Group", locationID: [node("1", "One")] },
          { ...group, name: "Group" },
          node("2", "Two"),
        ],
      }),
    ).toEqual({ duplicates: [], malformedCount: 0 });
  });

  test("checks the children of entries without an id", () => {
    expect(
      findDuplicateLocationIds(
        tree(
          { name: "North", locationID: [node("1a", "First")] },
          { name: "South", locationID: [node("1a", "Second")] },
        ),
      ),
    ).toEqual({
      duplicates: [{ id: "1a", names: ["First", "Second"] }],
      malformedCount: 0,
    });
  });

  test.each([
    ["a null entry", null],
    ["a text entry", "1a"],
    ["a list as an entry", [node("1a", "Hidden")]],
    ["an object as an id", { id: { value: "1a" }, name: "Hidden" }],
    ["a boolean as an id", { id: false, name: "Hidden" }],
    ["an object as a child list", node("3", "Three", { id: "1a" })],
    ["text as a child list", node("3", "Three", "1a")],
  ])("counts %s as malformed and still checks the rest", (_, entry) => {
    expect(
      findDuplicateLocationIds(
        tree(node("1a", "First"), entry, node("1a", "Last")),
      ),
    ).toEqual({
      duplicates: [{ id: "1a", names: ["First", "Last"] }],
      malformedCount: 1,
    });
  });

  test("checks the children of an entry with a malformed id", () => {
    expect(
      findDuplicateLocationIds(
        tree(node(true, "Bad id", [node("1a", "First")]), node("1a", "Second")),
      ),
    ).toEqual({
      duplicates: [{ id: "1a", names: ["First", "Second"] }],
      malformedCount: 1,
    });
  });

  test("accepts leaves without a child list", () => {
    expect(
      findDuplicateLocationIds(
        tree({ id: "1", name: "One" }, node("2", "Two", null)),
      ),
    ).toEqual({ duplicates: [], malformedCount: 0 });
  });

  test.each([
    ["undefined", undefined],
    ["null", null],
    ["an object without a list", {}],
    ["a null list", { locationID: null }],
    ["a list of the wrong type", { locationID: { id: "1" } }],
  ])("returns null when the tree is %s", (_, locationData) => {
    expect(findDuplicateLocationIds(locationData)).toBeNull();
  });
});
