package dev.ocean.vpn;

import android.app.PendingIntent;
import android.content.*;
import android.net.VpnService;
import android.service.quicksettings.*;

public class Quick extends TileService {
  private static volatile Quick listening;

  static void refresh(Context c) {
    Quick tile = listening;
    if (tile != null) {
      new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
        if (listening == tile) tile.paint();
      });
      return;
    }
    TileService.requestListeningState(c, new ComponentName(c, Quick.class));
  }

  public void onStartListening() {
    super.onStartListening();
    listening = this;
    paint();
  }

  public void onStopListening() {
    if (listening == this) listening = null;
    super.onStopListening();
  }

  public void onDestroy() {
    if (listening == this) listening = null;
    super.onDestroy();
  }

  private void paint() {
    Tile t = getQsTile();
    if (t == null) return;
    t.setState(Tunnel.connected ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
    t.setSubtitle(Tunnel.phase);
    t.updateTile();
  }

  public void onClick() {
    if (isLocked()) {
      unlockAndRun(this::toggle);
      return;
    }
    toggle();
  }

  void toggle() {
    if (Tunnel.current != null) Tunnel.stop(this);
    else if (VpnService.prepare(this) == null && Relay.prefs(this).getBoolean("consent", false))
      Tunnel.start(this, Relay.prefs(this).getString("server", null));
    else {
      Intent i = new Intent(this, Home.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      if (android.os.Build.VERSION.SDK_INT >= 34)
        startActivityAndCollapse(
            PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE));
      else startActivityAndCollapse(i);
    }
    paint();
  }
}
