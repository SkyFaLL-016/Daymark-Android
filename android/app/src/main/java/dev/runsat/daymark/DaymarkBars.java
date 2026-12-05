package dev.runsat.daymark;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.view.Window;

import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = "DaymarkBars")
public class DaymarkBars extends Plugin {

    private Integer lastStatusColor = null;
    private Integer lastNavigationColor = null;

    @PluginMethod
    public void setColors(PluginCall call) {

        String status = call.getString("statusBar");
        String navigation = call.getString("navigationBar");

        if (status == null || navigation == null ||
            !status.matches("#[0-9a-fA-F]{6}") ||
            !navigation.matches("#[0-9a-fA-F]{6}")) {

            call.reject("Invalid system bar colors");
            return;
        }

        int statusColor = Color.parseColor(status);
        int navigationColor = Color.parseColor(navigation);

        getActivity().runOnUiThread(() -> {

            if (lastStatusColor != null &&
                lastNavigationColor != null &&
                lastStatusColor == statusColor &&
                lastNavigationColor == navigationColor) {

                call.resolve();
                return;
            }

            Window window = getActivity().getWindow();
            View decor = window.getDecorView();

            GradientDrawable background = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{statusColor, navigationColor}
            );

            decor.setBackground(background);

            if (Build.VERSION.SDK_INT < 35) {
                window.setStatusBarColor(statusColor);
                window.setNavigationBarColor(navigationColor);
            }

            if (Build.VERSION.SDK_INT >= 29) {
                window.setStatusBarContrastEnforced(false);
                window.setNavigationBarContrastEnforced(false);
            }

            WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(window, decor);

            controller.setAppearanceLightStatusBars(
                isLightColor(statusColor)
            );

            controller.setAppearanceLightNavigationBars(
                isLightColor(navigationColor)
            );

            lastStatusColor = statusColor;
            lastNavigationColor = navigationColor;

            call.resolve();
        });
    }

    private boolean isLightColor(int color) {

        double brightness =
            (Color.red(color) * 299 +
             Color.green(color) * 587 +
             Color.blue(color) * 114) / 1000.0;

        return brightness > 150;
    }
}