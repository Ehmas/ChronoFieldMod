package com.chronofield.causality;

import java.util.UUID;

/** Two dropped stacks growing into one: how many each held before and after. */
public record ItemMerge(UUID into, UUID from, int intoBefore, int fromBefore, int intoAfter, int fromAfter) {}
