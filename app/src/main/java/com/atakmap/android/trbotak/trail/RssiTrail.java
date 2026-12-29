package com.atakmap.android.trbotak.trail;

import android.content.Context;

import com.atakmap.android.maps.DefaultMapGroup;
import com.atakmap.android.maps.MapGroup;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.coremap.maps.assets.Icon;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.cloudrf.trbotak.R;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The bread crumb trail: one coloured, labelled dot per RSSI reading.
 *
 * Local to this device and not saved: crumbs are never sent as CoT, and go when ATAK
 * closes. Main thread only.
 */
public final class RssiTrail {

    /** Oldest crumbs go first past this; hours of driving, but a bounded map. */
    static final int MAX_CRUMBS = 1000;

    /** Closer than this, a parked radio updates its last crumb rather than piling up. */
    static final double MIN_SPACING_M = 5.0;

    private static final int ICON_PX = 24;

    private final MapView mapView;
    private final MapGroup group;
    private final String iconUri;
    private final ArrayDeque<Marker> crumbs = new ArrayDeque<>();
    private final Map<String, Marker> latest = new HashMap<>();

    public RssiTrail(MapView mapView, Context pluginContext) {
        this.mapView = mapView;
        this.iconUri = "android.resource://" + pluginContext.getPackageName()
                + "/" + R.drawable.rssi_dot;
        this.group = new DefaultMapGroup("TrboTAK RSSI trail");
        mapView.getRootGroup().addGroup(group);
    }

    public void drop(String radioKey, double lat, double lon, double dbm) {
        final GeoPoint point = new GeoPoint(lat, lon);

        final Marker last = latest.get(radioKey);
        if (last != null && last.getPoint().distanceTo(point) < MIN_SPACING_M) {
            paint(last, dbm);
            return;
        }

        final Marker crumb = new Marker(point, "trbotak-rssi-" + UUID.randomUUID());
        crumb.setType("trbotak-rssi");
        crumb.setMetaBoolean("adapt_marker_icon", false);   // keep our icon and colour
        crumb.setMetaBoolean("nevercot", true);
        crumb.setClickable(false);          // never steal a tap from what is beneath
        crumb.setAlwaysShowText(true);
        crumb.setZOrder(crumb.getZOrder() + 1);             // under the radio's marker
        paint(crumb, dbm);

        group.addItem(crumb);
        crumbs.addLast(crumb);
        latest.put(radioKey, crumb);

        if (crumbs.size() > MAX_CRUMBS) {
            final Marker oldest = crumbs.removeFirst();
            group.removeItem(oldest);
            latest.values().remove(oldest);
        }
    }

    private void paint(Marker crumb, double dbm) {
        crumb.setTitle(String.format(Locale.ENGLISH, "%.0f dBm", dbm));
        crumb.setIcon(new Icon.Builder()
                .setImageUri(Icon.STATE_DEFAULT, iconUri)
                .setColor(Icon.STATE_DEFAULT, HeatMap.colourFor(dbm))
                .setSize(ICON_PX, ICON_PX)
                .setAnchor(Icon.ANCHOR_CENTER, Icon.ANCHOR_CENTER)
                .build());
    }

    public void clear() {
        group.clearItems();
        crumbs.clear();
        latest.clear();
    }

    public void dispose() {
        clear();
        mapView.getRootGroup().removeGroup(group);
    }
}
