package com.dynamicroads.road.worldgen;

import com.dynamicroads.road.RoadConfig;

record BridgeSection(boolean pier, int ribDepth, boolean lantern, boolean weathered, int portalHeight,
                     boolean openSpandrel) {
    static BridgeSection at(long anchor, int length, int offset, int depth, boolean civic,
                            BridgeDesignCatalog.Design design) {
        int last = Math.max(1, length - 1);
        if (design.form().masonry()) return masonry(last, offset, depth, design);
        long seed = mix(anchor ^ (length * 0x9E3779B97F4A7C15L));
        int pitch = Math.max(6, design.pierSpacing() + Math.min(depth / 4, 6) - (civic ? 2 : 0));
        int bays = Math.max(1, Math.round((float) last / pitch));
        int bay = Math.min(bays - 1, offset * bays / last);
        if (offset < boundary(seed, bay, bays, last)) {
            bay--;
        } else if (bay + 1 < bays && offset >= boundary(seed, bay + 1, bays, last)) {
            bay++;
        }
        int start = boundary(seed, bay, bays, last);
        int width = boundary(seed, bay + 1, bays, last) - start;
        int local = offset - start;
        double progress = (double) local / width;
        double ratio = 0.12 + Math.min(0.32, depth / 50.0) + Math.floorMod(mix(seed + bay), 7) * 0.01;
        double rise = Math.min(depth, width * ratio + design.archDepth() * 0.25);
        int rib = 1 + (int) Math.round(rise * (1 - 4 * progress * (1 - progress)));
        int thickness = civic || depth >= 14 || width >= 16 ? 2 : 1;
        int interval = Math.max(5, RoadConfig.get().bridgeRailSpacing * (civic ? 1 : 2) + (civic ? 1 : 3));
        boolean light = offset % interval == 1 + Math.floorMod(mix(seed ^ (offset / interval)), 3);
        return new BridgeSection(local < thickness || offset == last, rib, light,
                !civic && Math.floorMod(mix(seed + offset), 6) == 0, 0, false);
    }

    private static BridgeSection masonry(int last, int offset, int depth, BridgeDesignCatalog.Design design) {
        var form = design.form();
        int bays = Math.max(1, Math.round((float) last / design.pierSpacing()));
        if (form == BridgeDesignCatalog.Form.TRIUMPHAL && last >= 16) bays = Math.max(2, bays + bays % 2);
        int start = 0;
        int end = last;
        if (form == BridgeDesignCatalog.Form.GRAND_SPAN && last >= 32) {
            int wing = last / 4;
            int wingBays = Math.max(1, Math.round((float) wing / design.bayLength()));
            if (offset < wing) {
                end = wing;
                bays = wingBays;
            } else if (offset >= last - wing) {
                start = last - wing;
                bays = wingBays;
            } else {
                start = wing;
                end = last - wing;
                bays = 1;
            }
        }
        int span = end - start;
        int bay = Math.min(bays - 1, (offset - start) * bays / span);
        int left = start + (bay * span + bays - 1) / bays;
        int right = start + ((bay + 1) * span + bays - 1) / bays;
        int distance = Math.min(offset - left, right - offset);
        int width = right - left;
        double horizontal = 1.0 - 2.0 * distance / width;
        double curve = form == BridgeDesignCatalog.Form.WATCHTOWER ? horizontal
                : 1.0 - Math.sqrt(1.0 - horizontal * horizontal);
        double rise = Math.min(Math.max(0, depth - 3), Math.min(design.archDepth(), width * 0.5));
        int rib = 2 + (int) Math.round(rise * curve);
        boolean pier = distance == 0 || width >= 16 && distance == 1;
        int portal = 0;
        if (form == BridgeDesignCatalog.Form.TRIUMPHAL && last >= 16 && offset == (last + 1) / 2) portal = 6;
        int nearestPier = offset - left <= right - offset ? bay : bay + 1;
        if (form == BridgeDesignCatalog.Form.WATCHTOWER && last >= 24 && distance <= 1
                && (nearestPier == 1 || nearestPier == bays - 1 || nearestPier == bays / 2)) {
            portal = distance == 0 ? 10 : 9;
        }
        boolean open = switch (form) {
            case GORGE -> distance % design.bayLength() != 0;
            case CLOISTER -> distance == 1;
            default -> false;
        };
        return new BridgeSection(pier, rib, distance == 0 && portal == 0,
                form == BridgeDesignCatalog.Form.CLOISTER && distance <= 2, portal, open && rib >= 4);
    }

    private static int boundary(long seed, int index, int count, int last) {
        if (index == 0 || index == count) return index == 0 ? 0 : last;
        return Math.round((float) index * last / count) + Math.floorMod(mix(seed + index), 3) - 1;
    }

    private static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
        value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
        return value ^ (value >>> 31);
    }
}
