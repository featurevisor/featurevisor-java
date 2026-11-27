package com.featurevisor.schemas;

import java.util.List;

/** Where validation is in a value: its path, its message path and the schema messages around it. */
final class Position extends Messages.Lookup {
    final List<Object> path;

    Position(List<Object> path, List<String> mpath, List<Messages.Scope> scopes, String title) {
        super(mpath, scopes, title, null);
        this.path = path;
    }

    Position(List<Object> path, Messages.Lookup lookup) {
        super(lookup.mpath, lookup.scopes, lookup.title, lookup.own);
        this.path = path;
    }
}
