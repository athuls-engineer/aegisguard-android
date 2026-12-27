package org.aegisguard.android;

import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Android Quick Settings Notification Shade Tile.
 * Enables 1-click toggling of systemwide ad blocking without having to open the app.
 */
public class AegisTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTileState();
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean active = AegisVpnService.isRunning.get();
        boolean paused = AegisVpnService.isPaused();

        if (active && paused) {
            Intent resumeIntent = new Intent(this, AegisVpnService.class);
            resumeIntent.setAction(AegisVpnService.ACTION_RESUME);
            startService(resumeIntent);
        } else if (active) {
            Intent stopIntent = new Intent(this, AegisVpnService.class);
            stopIntent.setAction(AegisVpnService.ACTION_STOP);
            startService(stopIntent);
        } else {
            if (VpnService.prepare(this) != null) {
                Intent launchIntent = new Intent(this, MainActivity.class);
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (Build.VERSION.SDK_INT >= 34) {
                    startActivityAndCollapse(android.app.PendingIntent.getActivity(
                        this, 0, launchIntent,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE
                    ));
                } else {
                    startActivityAndCollapse(launchIntent);
                }
                return;
            }
            Intent startIntent = new Intent(this, AegisVpnService.class);
            startIntent.setAction(AegisVpnService.ACTION_START);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(startIntent);
            } else {
                startService(startIntent);
            }
        }

        updateTileState();
    }

    private void updateTileState() {
        Tile tile = getQsTile();
        if (tile == null) return;

        boolean active = AegisVpnService.isRunning.get();
        boolean paused = AegisVpnService.isPaused();
        tile.setLabel(getString(R.string.tile_name));
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            tile.setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat_shield));
        }

        if (active && !paused) {
            tile.setState(Tile.STATE_ACTIVE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.setSubtitle("Protected");
            }
        } else if (active && paused) {
            tile.setState(Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.setSubtitle("Snoozed");
            }
        } else {
            tile.setState(Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.setSubtitle("Standby");
            }
        }
        tile.updateTile();
    }
}
