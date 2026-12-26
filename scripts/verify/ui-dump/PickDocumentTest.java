package com.feelime.verify.uidump;

import com.android.uiautomator.core.UiDevice;
import com.android.uiautomator.core.UiObject;
import com.android.uiautomator.core.UiSelector;
import com.android.uiautomator.testrunner.UiAutomatorTestCase;

/** DocumentsUI can have null children that crash the Android 14 XML dumper.
 * Query a specific visible file via accessibility, without dumping the tree. */
public final class PickDocumentTest extends UiAutomatorTestCase {
    public void testSaveBackup() throws Exception {
        UiObject save = new UiObject(new UiSelector().packageNameMatches("com[.](google[.])?android[.]documentsui")
                .resourceId("android:id/button1").enabled(true));
        if (!save.waitForExists(10000)) throw new AssertionError("Save button unavailable");
        reportCenter(save);
    }

    public void testPickFile() throws Exception {
        String name = getParams().getString("filename");
        if (name == null || !name.matches("[a-z][0-9]+[.](txt|zip)")) throw new AssertionError("test file name");
        UiDevice device = UiDevice.getInstance();
        UiObject file = new UiObject(new UiSelector().packageNameMatches("com[.](google[.])?android[.]documentsui").text(name));
        if (!file.waitForExists(4000)) {
            UiObject roots = new UiObject(new UiSelector().descriptionMatches("Show roots|显示根目录|导航抽屉"));
            if (!roots.exists() || !roots.click()) throw new AssertionError("no roots in " + device.getCurrentPackageName());
            UiObject downloads = new UiObject(new UiSelector().textMatches("Downloads|Download|下载"));
            if (!downloads.click()) throw new AssertionError("Downloads unavailable");
        }
        if (!file.waitForExists(10000)) throw new AssertionError("missing " + name);
        reportCenter(file);
    }

    private void reportCenter(UiObject file) throws Exception {
        android.graphics.Rect bounds = file.getBounds();
        android.os.Bundle result = new android.os.Bundle();
        result.putString("fileCenter", bounds.centerX() + "," + bounds.centerY());
        getAutomationSupport().sendStatus(2, result);
    }
}
