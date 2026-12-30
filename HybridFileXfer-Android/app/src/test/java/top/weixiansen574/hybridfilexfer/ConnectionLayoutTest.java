package top.weixiansen574.hybridfilexfer;

import static org.junit.Assert.*;

import android.view.View;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "en-rUS-w320dp-h480dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ConnectionLayoutTest {
    @Test public void compactEnglishHeaderAndButtonsFit() {
        checkCompactLayout();
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h480dp-xhdpi")
    public void compactChineseLayoutFitsLargeFont() {
        RuntimeEnvironment.setFontScale(1.3f);
        try {
            checkCompactLayout();
        } finally {
            RuntimeEnvironment.setFontScale(1f);
        }
    }

    private void checkCompactLayout() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            View content = activity.findViewById(android.R.id.content);
            float density = activity.getResources().getDisplayMetrics().density;
            int width = Math.round(320 * density);
            int height = Math.round(480 * density);
            content.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            content.layout(0, 0, width, height);
            View mode = activity.findViewById(R.id.spinner_mode);
            View refresh = activity.findViewById(R.id.refresh);
            assertTrue(mode.getWidth() > 0);
            assertTrue(mode.getRight() < refresh.getLeft());
            assertTrue(activity.findViewById(R.id.rec_view_net_cards).getHeight() > 0);
            for (int id : new int[]{R.id.usb_only, R.id.select_lan, R.id.start_server, R.id.to_transfer}) {
                TextView button = activity.findViewById(id);
                assertTrue(button.getWidth() > 0);
                assertNotNull(button.getLayout());
                int required = button.getLayout().getHeight() + button.getCompoundPaddingTop()
                        + button.getCompoundPaddingBottom();
                assertTrue(button.getText().toString(), required <= button.getHeight());
                for (int line = 0; line < button.getLineCount(); line++) {
                    assertEquals(0, button.getLayout().getEllipsisCount(line));
                }
            }
        }
    }
}
