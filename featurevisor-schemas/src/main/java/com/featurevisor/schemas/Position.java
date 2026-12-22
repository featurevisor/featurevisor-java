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
    private final Object key;
    /** The message path's own step, or null for a position that adds none, such as an extra key's. */
    private final String mkey;
    private final int depth;
    private final int mdepth;
    private List<Object> path;
    private List<String> mpath;
    final List<Messages.Scope> scopes;
    final String title;
    /** The message an {@code issues} entry words its issue by. */
    final String own;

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

    private Position(Position parent, Object key, String mkey, List<Messages.Scope> scopes, String title) {
        this.parent = parent;
        this.key = key;
        this.mkey = mkey;
        this.depth = parent.depth + 1;
        this.mdepth = parent.mdepth + (mkey == null ? 0 : 1);
        this.scopes = scopes;
        this.title = title;
        this.own = null;
    }

    /** The same place with other scopes and title, such as inside a node that brings messages or a title. */
    private Position(Position same, List<Messages.Scope> scopes, String title) {
        this.parent = same.parent;
        this.key = same.key;
        this.mkey = same.mkey;
        this.depth = same.depth;
        this.mdepth = same.mdepth;
        this.path = same.path;
        this.mpath = same.mpath;
        this.scopes = scopes;
        this.title = title;
        this.own = same.own;
    }

    /** A step into the value: its key or index, and the message path's step, or null for none. */
    Position child(Object key, String mkey) {
        return new Position(this, key, mkey, scopes, null);
    }

    /** A step with scopes and a title of its own, for the place a missing key is reported at. */
    Position child(Object key, String mkey, List<Messages.Scope> scopes, String title) {
        return new Position(this, key, mkey, scopes, title);
    }

    Position with(List<Messages.Scope> scopes, String title) {
        return new Position(this, scopes, title);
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
