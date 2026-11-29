package com.featurevisor.schemas;

import java.util.List;

/** Where validation is in a value: its path, its message path and the schema messages around it. */
final class Position extends Messages.Lookup {
    final List<Object> path;

    Position(List<Object> path, List<String> mpath, List<Messages.Scope> scopes, String title) {
        this(path, mpath, scopes, title, null);
    }

    /** With the message an {@code issues} entry words its issue by. */
    Position(List<Object> path, List<String> mpath, List<Messages.Scope> scopes, String title, String own) {
        super(mpath, scopes, title, own);
        this.path = path;
    }
}
