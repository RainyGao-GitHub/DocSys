package com.DocSystem.agent.tool;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

/** Pure product lifecycle regression; no model, service, filesystem fixture or backend calls. */
public class TestProductRelocation {
    private static int pass;
    private static int fail;

    public static void main(String[] args) {
        renameAndMoveFiles();
        directoryBoundaries();
        comparisonSides();
        comparisonIdentity();
        collisionsAndCapacity();
        lifecycleAndHistory();
        unchangedInputs();
        coordinateMatrix();
        System.out.println("TestProductRelocation: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    private static void renameAndMoveFiles() {
        AgentProductLink.Product target = file(7, "notes/", "draft.docx", 41);
        target.action = "modified";
        AgentProductLink.Product neighbor = file(7, "notes/", "draft.docx.bak", 42);
        AgentProductLink.Product otherPath = file(7, "other/", "draft.docx", 43);
        AgentProductLink.Product otherRepo = file(8, "notes/", "draft.docx", 44);
        List<AgentProductLink.Product> products = list(target, neighbor, otherPath, otherRepo);
        String untouched = AgentProductLink.marker(list(neighbor, otherPath, otherRepo));
        AgentProductLink.relocate(products, 7, "/notes//./", "draft.docx", "notes", "final.docx");
        check("file rename keeps object, position and action", products.size() == 4 && products.get(0) == target
                && "modified".equals(target.action));
        check("file rename updates exact locator and clears old docId", "notes/".equals(target.path)
                && "final.docx".equals(target.name) && target.docId == null);
        check("file rename preserves suffix neighbors, other parents and other repositories",
                untouched.equals(AgentProductLink.marker(list(neighbor, otherPath, otherRepo))));
        AgentProductLink.relocate(products, 7, "notes/", "final.docx", null, null);
        check("move to root retains omitted name", "".equals(target.path) && "final.docx".equals(target.name));
        AgentProductLink.relocate(products, 7, "", "final.docx", "archive/2026", "");
        check("move from root retains empty destination name", "archive/2026/".equals(target.path)
                && "final.docx".equals(target.name));
        String once = AgentProductLink.marker(products);
        AgentProductLink.relocate(products, 7, "", "final.docx", "archive/2026", "");
        check("repeating a completed move does not move unrelated cards", once.equals(AgentProductLink.marker(products)));
    }

    private static void directoryBoundaries() {
        AgentProductLink.Product root = file(7, "parent/", "work", 1);
        AgentProductLink.Product child = file(7, "parent/work/", "a.txt", 2);
        AgentProductLink.Product deep = file(7, "parent/work/sub/deep/", "a.txt", 3);
        AgentProductLink.Product repeated = file(7, "parent/work/work/", "work", 4);
        List<AgentProductLink.Product> unaffected = list(
                file(7, "parent/work-old/", "a.txt", 5),
                file(7, "parent/work2/", "a.txt", 6),
                file(7, "parent/", "work-old", 7),
                file(7, "other/parent/work/", "a.txt", 8),
                file(8, "parent/work/", "a.txt", 9),
                file(7, "parent/Work/", "a.txt", 10));
        List<AgentProductLink.Product> products = list(root, child, deep, repeated);
        products.addAll(unaffected);
        String before = AgentProductLink.marker(unaffected);
        AgentProductLink.relocate(products, 7, "parent", "work", "/archive//./", "published");
        check("directory itself follows move and rename", "archive/".equals(root.path) && "published".equals(root.name));
        check("immediate descendants follow directory", "archive/published/".equals(child.path) && "a.txt".equals(child.name));
        check("deep descendants retain relative paths", "archive/published/sub/deep/".equals(deep.path));
        check("only the leading directory is replaced", "archive/published/work/".equals(repeated.path)
                && "work".equals(repeated.name));
        check("all relocated directory IDs are invalidated", root.docId == null && child.docId == null
                && deep.docId == null && repeated.docId == null);
        check("directory matching respects slash, parent, case and repository boundaries",
                before.equals(AgentProductLink.marker(unaffected)));
        AgentProductLink.relocate(products, 7, "archive/", "published", "", "root-work");
        check("directory can move back to root", "root-work/sub/deep/".equals(deep.path)
                && "".equals(root.path) && "root-work".equals(root.name));
    }

    private static void comparisonSides() {
        AgentProductLink.Product left = AgentProductLink.compareOf(7, "work/", "a.txt", 8, "work/", "a.txt");
        left.pair.getJSONObject("left").put("docId", 10L);
        left.pair.getJSONObject("right").put("docId", 11L);
        left.pair.getJSONObject("left").put("label", "keep metadata");
        AgentProductLink.Product right = AgentProductLink.compareOf(8, "work/", "a.txt", 7, "work/", "a.txt");
        AgentProductLink.Product both = AgentProductLink.compareOf(7, "work/", "a.txt", 7, "work/sub/", "b.txt");
        AgentProductLink.Product dirs = AgentProductLink.compareOfDir(7, "", "work", 8, "", "work");
        AgentProductLink.Product nestedDirs = AgentProductLink.compareOfDir(8, "", "reference", 7, "work/sub/", "deep");
        AgentProductLink.Product unaffected = AgentProductLink.compareOf(8, "work/", "a.txt", 9, "work/", "a.txt");
        AgentProductLink.Product prefixNeighbor = AgentProductLink.compareOf(7, "work-old/", "a.txt", 7, "work2/", "a.txt");
        List<AgentProductLink.Product> products = list(left, right, both, dirs, nestedDirs, unaffected, prefixNeighbor);
        String before = AgentProductLink.marker(list(unaffected, prefixNeighbor));
        AgentProductLink.relocate(products, 7, "", "work", "archive/", "done");
        check("comparison left follows its own repository", "archive/done/".equals(side(left, "left").getString("path"))
                && "work/".equals(side(left, "right").getString("path")));
        check("comparison right follows its repository despite a different outer vid",
                "archive/done/".equals(side(right, "right").getString("path")) && Integer.valueOf(8).equals(right.vid));
        check("comparison updates both matching sides independently",
                "archive/done/".equals(side(both, "left").getString("path"))
                && "archive/done/sub/".equals(side(both, "right").getString("path")));
        check("only affected side IDs are cleared", !side(left, "left").containsKey("docId")
                && Long.valueOf(11).equals(side(left, "right").getLong("docId")));
        check("comparison metadata and action survive relocation", "keep metadata".equals(side(left, "left").getString("label"))
                && side(left, "left").getIntValue("docType") == 1 && "compare".equals(left.action));
        check("directory comparison labels track exact directory renames", "done/ ⟷ work/".equals(dirs.name)
                && "dir".equals(side(dirs, "left").getString("kind")) && "archive/".equals(side(dirs, "left").getString("path")));
        check("nested directory comparison retains leaf name and relative path",
                "archive/done/sub/".equals(side(nestedDirs, "right").getString("path")) && "reference/ ⟷ deep/".equals(nestedDirs.name));
        check("unrelated repositories and prefix comparisons keep equivalent JSON",
                before.equals(AgentProductLink.marker(list(unaffected, prefixNeighbor))));
        AgentProductLink.relocate(products, 7, "archive/done/", "a.txt", "final/", "renamed.txt");
        check("comparison labels follow file rename on either side", "renamed.txt ⟷ a.txt".equals(left.name)
                && "a.txt ⟷ renamed.txt".equals(right.name) && "renamed.txt ⟷ b.txt".equals(both.name));
        List<AgentProductLink.Product> parsed = AgentProductLink.parse(AgentProductLink.marker(products));
        check("relocated comparisons survive marker serialization", parsed.size() == products.size()
                && side(parsed.get(0), "left").equals(side(left, "left")) && parsed.get(3).name.equals(dirs.name));
        AgentProductLink.Product self = AgentProductLink.compareOfDir(7, "", "work", 7, "", "work");
        AgentProductLink.relocate(list(self), 7, "", "work", "archive/", "done");
        check("directory comparison updates both exact targets", "done/ ⟷ done/".equals(self.name)
                && "archive/".equals(side(self, "left").getString("path"))
                && "archive/".equals(side(self, "right").getString("path")));
    }

    private static void comparisonIdentity() {
        AgentProductLink.Product a = AgentProductLink.compareOf(1, "one/", "same.txt", 2, "", "other.txt");
        AgentProductLink.Product b = AgentProductLink.compareOf(1, "two/", "same.txt", 2, "", "other.txt");
        AgentProductLink.Product c = AgentProductLink.compareOf(1, "one/", "same.txt", 3, "", "other.txt");
        AgentProductLink.Product d = AgentProductLink.compareOf(1, "one/", "same.txt", 2, "else/", "other.txt");
        List<AgentProductLink.Product> products = new ArrayList<>();
        for (AgentProductLink.Product p : list(a, b, c, d)) AgentProductLink.add(products, p);
        check("same labels with different paths or repositories do not deduplicate", products.size() == 4);
        AgentProductLink.Product alias = AgentProductLink.compareOf(1, "/one//./", "same.txt", 2, "", "other.txt");
        alias.pair.getJSONObject("left").put("docId", 99L);
        AgentProductLink.add(products, alias);
        check("same comparison locators deduplicate independent of IDs and path spelling", products.size() == 4);
        check("comparison identity preserves left-right order", !a.key().equals(
                AgentProductLink.compareOf(2, "", "other.txt", 1, "one/", "same.txt").key()));
        AgentProductLink.Product directory = AgentProductLink.compareOfDir(1, "one/", "same.txt", 2, "", "other.txt");
        check("directory and file comparisons have distinct identity", !a.key().equals(directory.key()));
        AgentProductLink.Product textKind = AgentProductLink.compareOf(1, "one/", "same.txt", 2, "", "other.txt");
        side(textKind, "right").put("docType", 2);
        check("comparison document kinds remain distinct", !a.key().equals(textKind.key()));
        check("comparison coordinate separators cannot collide",
                !AgentProductLink.compareOf(1, "", "a|b ⟷ c", 2, "", "d").key().equals(
                AgentProductLink.compareOf(1, "", "a|b", 2, "", "c ⟷ d").key()));
        check("all equal-label comparisons survive history marker parsing",
                AgentProductLink.parse(AgentProductLink.marker(products)).size() == 4);
    }

    private static void collisionsAndCapacity() {
        for (boolean destinationFirst : new boolean[]{false, true}) {
            AgentProductLink.Product source = file(1, "old/", "a.txt", 1);
            AgentProductLink.Product destination = file(1, "new/", "b.txt", 2);
            destination.action = "modified";
            List<AgentProductLink.Product> products = destinationFirst ? list(destination, source) : list(source, destination);
            AgentProductLink.Product first = products.get(0);
            String lastAction = products.get(1).action;
            AgentProductLink.relocate(products, 1, "old/", "a.txt", "new/", "b.txt");
            check("destination collision keeps first position and last action: " + destinationFirst,
                    products.size() == 1 && products.get(0) == first && lastAction.equals(first.action));
            check("destination collision never retains a stale ID: " + destinationFirst, first.docId == null);
        }
        AgentProductLink.Product destination = AgentProductLink.compareOf(1, "new/", "b.txt", 2, "", "c.txt");
        side(destination, "left").put("docId", 123L);
        AgentProductLink.Product source = AgentProductLink.compareOf(1, "old/", "a.txt", 2, "", "c.txt");
        List<AgentProductLink.Product> comparisons = list(destination, source);
        AgentProductLink.relocate(comparisons, 1, "old/", "a.txt", "new/", "b.txt");
        check("relocated identical comparisons deduplicate without stale side IDs", comparisons.size() == 1
                && !side(comparisons.get(0), "left").containsKey("docId"));
        List<AgentProductLink.Product> full = new ArrayList<>();
        for (int i = 0; i < AgentProductLink.MAX_ITEMS; i++) AgentProductLink.add(full, file(1, "", "file" + i, i + 1));
        AgentProductLink.Product last = full.get(full.size() - 1);
        AgentProductLink.relocate(full, 1, "", last.name, "moved/", "renamed");
        check("relocation still works at the card limit without adding a card", full.size() == AgentProductLink.MAX_ITEMS
                && full.get(full.size() - 1) == last && "moved/".equals(last.path));
        AgentProductLink.add(full, AgentProductLink.of(1, "moved/", "renamed", null, "modified"));
        check("later write deduplicates against relocated coordinates", full.size() == AgentProductLink.MAX_ITEMS
                && "modified".equals(last.action));
        AgentProductLink.Product child = file(1, "old/sub/", "a.txt", 1);
        AgentProductLink.Product existing = file(1, "new/sub/", "a.txt", 2);
        List<AgentProductLink.Product> descendants = list(child, existing);
        AgentProductLink.relocate(descendants, 1, "", "old", "", "new");
        check("directory descendant collision produces one current card", descendants.size() == 1
                && "new/sub/".equals(descendants.get(0).path) && descendants.get(0).docId == null);
    }

    private static void lifecycleAndHistory() {
        AgentProductLink.Product file = file(1, "work/sub/", "file.txt", 1);
        AgentProductLink.Product compare = AgentProductLink.compareOf(2, "", "reference.txt", 1, "work/sub/", "file.txt");
        List<AgentProductLink.Product> products = list(file, compare);
        String history = AgentProductLink.appendFooter("Created", products);
        AgentProductLink.relocate(products, 1, "", "work", "", "renamed");
        AgentProductLink.relocate(products, 1, "renamed/sub/", "file.txt", "archive/", null);
        check("sequential directory and file moves update current cards", "archive/".equals(file.path)
                && "archive/".equals(side(compare, "right").getString("path")));
        AgentProductLink.removeDeleted(products, 1, "work/sub/", "file.txt");
        check("deleting the old path does not remove relocated cards", products.size() == 2);
        AgentProductLink.removeDeleted(products, 1, "", "archive");
        check("deleting the destination directory removes file and compare cards", products.isEmpty());
        List<AgentProductLink.Product> old = AgentProductLink.parse(history);
        check("stored history locators remain unchanged without guessed redirects", old.size() == 2
                && "work/sub/".equals(old.get(0).path) && Long.valueOf(1).equals(old.get(0).docId)
                && "work/sub/".equals(side(old.get(1), "right").getString("path")));
        AgentProductLink.add(products, file(1, "archive/", "file.txt", 2));
        check("a later creation can register a new card after deletion", products.size() == 1 && products.get(0).docId == 2L);
        for (String tool : new String[]{"rename_doc", "move_doc", "copy_doc"}) {
            check(tool + " still cannot create a card", !AgentProductLink.isProductTool(tool)
                    && AgentProductLink.fromResult(tool, JSON.parseObject("{vid:1,path:'archive/',name:'file.txt'}"), file) == null);
        }
    }

    private static void unchangedInputs() {
        List<AgentProductLink.Product> products = list(file(1, "work/", "a.txt", 5));
        String before = AgentProductLink.marker(products);
        AgentProductLink.relocate(null, 1, "work/", "a.txt", "dest/", "b.txt");
        AgentProductLink.relocate(products, null, "work/", "a.txt", "dest/", "b.txt");
        AgentProductLink.relocate(products, 1, "work/", null, "dest/", "b.txt");
        AgentProductLink.relocate(products, 1, "work/", "  ", "dest/", "b.txt");
        AgentProductLink.relocate(products, 2, "work/", "a.txt", "dest/", "b.txt");
        AgentProductLink.relocate(products, 1, "other/", "a.txt", "dest/", "b.txt");
        AgentProductLink.relocate(products, 1, "/work//./", "a.txt", "work", "a.txt");
        check("missing locator, unrelated move and no-op keep complete product metadata", before.equals(AgentProductLink.marker(products)));
        List<AgentProductLink.Product> empty = new ArrayList<>();
        AgentProductLink.relocate(empty, 1, "", "work", "", "new");
        check("relocation never creates cards in an empty list", empty.isEmpty());
        AgentProductLink.Product unicode = file(1, "资料/", "带\"引号\".docx", 3);
        AgentProductLink.relocate(list(unicode), 1, "资料", "带\"引号\".docx", "归档/", "最终版.docx");
        check("Unicode and quoted names match literally", "归档/".equals(unicode.path) && "最终版.docx".equals(unicode.name));
    }

    private static void coordinateMatrix() {
        for (int repository : new int[]{1, 2}) {
            for (String path : new String[]{"base/", "base/work/", "base/work/sub/", "base/work-old/", "base/work2/", "else/base/work/"}) {
                for (String name : new String[]{"work", "a.txt", "work-old"}) {
                    AgentProductLink.Product product = file(repository, path, name, 41);
                    String absolute = path + name;
                    boolean affected = repository == 1 && (absolute.equals("base/work") || absolute.startsWith("base/work/"));
                    String expected = affected ? "dest/new" + absolute.substring("base/work".length()) : absolute;
                    AgentProductLink.relocate(list(product), 1, "base/", "work", "dest/", "new");
                    check("coordinate matrix " + repository + ":" + absolute, expected.equals(product.path + product.name)
                            && product.vid == repository && (affected ? product.docId == null : Long.valueOf(41).equals(product.docId)));
                }
            }
        }
    }

    private static AgentProductLink.Product file(int vid, String path, String name, long id) {
        return AgentProductLink.of(vid, path, name, id, "new");
    }

    private static JSONObject side(AgentProductLink.Product product, String name) {
        return product.pair.getJSONObject(name);
    }

    private static List<AgentProductLink.Product> list(AgentProductLink.Product... products) {
        return new ArrayList<>(Arrays.asList(products));
    }

    private static void check(String label, boolean condition) {
        if (condition) { pass++; System.out.println("[PASS] " + label); }
        else { fail++; System.out.println("[FAIL] " + label); }
    }
}
