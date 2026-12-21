package pl.qbanin.anyautodex;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile (the phone's own quick settings): shows the DeX session state; a tap
 * starts it, another tap (while running) stops it.
 */
public final class DexTileService extends TileService {
    private final Runnable refresh = this::updateTile;

    @Override
    public void onStartListening() {
        super.onStartListening();
        DexSession.get().addListener(refresh);
        updateTile();
    }

    @Override
    public void onStopListening() {
        DexSession.get().removeListener(refresh);
        super.onStopListening();
    }

    @Override
    public void onClick() {
        DexSession session = DexSession.get();
        if (session.state() == DexSession.ACTIVE) session.stop();
        else session.start(getApplicationContext());
    }

    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        int state = DexSession.get().state();
        switch (state) {
            case DexSession.ACTIVE:
                tile.setState(Tile.STATE_ACTIVE);
                tile.setContentDescription(getString(R.string.tile_dex_running));
                break;
            case DexSession.STARTING:
                tile.setState(Tile.STATE_ACTIVE);
                tile.setContentDescription(getString(R.string.tile_dex_starting));
                break;
            default:
                tile.setState(Tile.STATE_INACTIVE);
                tile.setContentDescription(getString(R.string.tile_dex_off));
        }
        tile.updateTile();
    }
}
