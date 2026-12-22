package com.featurevisor.schemas;

import java.util.ArrayList;
import java.util.List;

/**
 * Where validation is in a value: its path, its message path and the schema messages around it. A
 * position keeps its parent and its own key, and builds the lists only when asked, since a value that
 * passes reports nothing and never asks.
 */
final class Position {
    private final Position parent;
    private Object key;
    /** The message path's own step, or null for a position that adds none, such as an extra key's. */
    private String mkey;
    private int depth;
    private int mdepth;
    private List<Object> path;
    private List<String> mpath;
    List<Messages.Scope> scopes;
    String title;
    /** For a value of an open object, its key, which every issue about the value carries in its params. */
    String valueKey;
    /** For a list's item without a title of its own, the list's, which its issues carry instead. */
    String listTitle;
    /** The message an {@code issues} entry words its issue by. */
    final String own;
    /** The one position a walk moves from one field or item to the next, made when first asked for. */
    private Position next;

    Position(List<Object> path, List<String> mpath, List<Messages.Scope> scopes, String title) {
        this(path, mpath, scopes, title, null);
    }

    Position(List<Object> path, List<String> mpath, List<Messages.Scope> scopes, String title, String own) {
        this.parent = null;
        this.key = null;
        this.mkey = null;
        this.depth = path.size();
        this.mdepth = mpath.size();
        this.path = path;
        this.mpath = mpath;
        this.scopes = scopes;
        this.title = title;
        this.own = own;
    }

    private Position(Position parent) {
        this.parent = parent;
        this.own = null;
    }

    /**
     * A step into the value: its key or index, and the message path's step, or null for none. The same
     * object each time for a position, moved to the next field or item, which is safe since nothing keeps
     * a position once the walk below it returns: an issue takes its path and its words as it is reported.
     * It begins with the scopes of the position it steps from and no title.
     */
    Position child(Object key, String mkey) {
        Position step = next;
        if (step == null) step = next = new Position(this);
        step.key = key;
        step.mkey = mkey;
        step.depth = depth + 1;
        step.mdepth = mdepth + (mkey == null ? 0 : 1);
        step.path = null;
        step.mpath = null;
        step.scopes = scopes;
        step.title = null;
        step.listTitle = null;
        step.valueKey = "*".equals(mkey) ? String.valueOf(key) : null;
        return step;
    }

    /** A list's item, which takes the list's title where it has none of its own, the nearest list's where lists nest. */
    Position item(int index) {
        Position step = child(index, "[]");
        step.listTitle = title != null ? title : listTitle;
        return step;
    }

    /** A step with scopes and a title of its own, for the place a missing key is reported at, which is its own position. */
    Position child(Object key, String mkey, List<Messages.Scope> scopes, String title) {
        Position step = new Position(this);
        step.key = key;
        step.mkey = mkey;
        step.depth = depth + 1;
        step.mdepth = mdepth + (mkey == null ? 0 : 1);
        step.scopes = scopes;
        step.title = title;
        return step;
    }

    int pathLength() { return depth; }

    int mpathLength() { return mdepth; }

    /** The path of keys and indexes, built on first use. */
    List<Object> path() {
        if (path == null) {
            Object[] steps = new Object[depth];
            Position at = this;
            int index = depth;
            while (at.path == null) {
                steps[--index] = at.key;
                at = at.parent;
            }
            List<Object> built = new ArrayList<>(depth);
            built.addAll(at.path);
            for (int each = at.path.size(); each < depth; each++) built.add(steps[each]);
            path = built;
        }
        return path;
    }

    /** The message path, with {@code []} for items and {@code *} for an open object's values, built on first use. */
    List<String> mpath() {
        if (mpath == null) {
            String[] steps = new String[mdepth];
            Position at = this;
            int index = mdepth;
            while (at.mpath == null) {
                if (at.mkey != null) steps[--index] = at.mkey;
                at = at.parent;
            }
            List<String> built = new ArrayList<>(mdepth);
            built.addAll(at.mpath);
            for (int each = at.mpath.size(); each < mdepth; each++) built.add(steps[each]);
            mpath = built;
        }
        return mpath;
    }
}
