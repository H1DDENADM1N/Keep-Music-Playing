package com.keepmusic.playing;

import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.util.Properties;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.service.XposedService;

final class RemoteConfigStore {
    private static final String FILE_NAME = "keep_music_playing.properties";

    private RemoteConfigStore() {
    }

    static void publish(XposedService service, ModuleConfig config) {
        if (service == null) {
            return;
        }
        Properties properties = new Properties();
        properties.setProperty(ModuleConfig.KEY_ENABLED, Boolean.toString(config.enabled));
        properties.setProperty(ModuleConfig.KEY_PACKAGES, String.join("\n", config.packages));
        properties.setProperty(ModuleConfig.KEY_MODE, Integer.toString(config.mode));
        properties.setProperty(ModuleConfig.KEY_CALL_POLICY, Integer.toString(config.callPolicy));
        properties.setProperty(ModuleConfig.KEY_LOWER_PLAYBACK,
                Boolean.toString(config.lowerOnOtherPlayback));
        properties.setProperty(ModuleConfig.KEY_LOWER_RECORDING,
                Boolean.toString(config.lowerOnOtherRecording));
        properties.setProperty(ModuleConfig.KEY_ATTENUATION,
                Integer.toString(config.attenuationPercent));
        properties.setProperty(ModuleConfig.KEY_COUNT_PROTECTED,
                Boolean.toString(config.countOtherProtected));

        try (ParcelFileDescriptor descriptor = service.openRemoteFile(FILE_NAME);
             FileOutputStream output = new FileOutputStream(descriptor.getFileDescriptor())) {
            FileChannel channel = output.getChannel();
            channel.position(0);
            channel.truncate(0);
            properties.store(output, null);
            channel.force(true);
        } catch (IOException | RuntimeException error) {
            android.util.Log.w("KMP-Config", "Unable to publish remote config", error);
        }
    }

    static Properties read(XposedModule module) {
        try (ParcelFileDescriptor descriptor = module.openRemoteFile(FILE_NAME);
             FileInputStream input = new FileInputStream(descriptor.getFileDescriptor())) {
            Properties properties = new Properties();
            properties.load(input);
            return properties;
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }
}
