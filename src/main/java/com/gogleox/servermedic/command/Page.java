package com.gogleox.servermedic.command;

import java.util.List;

/** One page of a longer list. Pages count from 1. */
record Page<T>(List<T> items, int number, int total) {
    static final int SIZE = 10;

    /** @return null if there is no such page */
    static <T> Page<T> of(List<T> all, int number) {
        int total = Math.max(1, (all.size() + SIZE - 1) / SIZE);
        if (number < 1 || number > total) {
            return null;
        }
        int from = (number - 1) * SIZE;
        return new Page<>(all.subList(from, Math.min(all.size(), from + SIZE)), number, total);
    }
}
