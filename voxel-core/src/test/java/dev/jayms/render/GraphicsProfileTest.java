package dev.jayms.render;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static dev.jayms.render.GraphicsProfile.*;
import static org.junit.jupiter.api.Assertions.*;
class GraphicsProfileTest {
 @TempDir Path dir;
 @Test void terrainCacheMigratesByPresetAndAcceptsOnlyPublishedSizes() {
  for (var entry : Map.of(Preset.LOW,64, Preset.BALANCED,128, Preset.HIGH,256, Preset.ULTRA,384, Preset.CUSTOM,128).entrySet()) {
   var profile = preset(entry.getKey());
   var legacy = profile.properties();
   legacy.remove("TERRAIN_CACHE");
   assertEquals(profile, parse(legacy));
   assertEquals(entry.getValue(), profile.integer(Key.TERRAIN_CACHE));
   assertEquals(512, parse(profile.with(Key.TERRAIN_CACHE,"512").properties()).integer(Key.TERRAIN_CACHE));
   assertThrows(IllegalArgumentException.class, () -> profile.with(Key.TERRAIN_CACHE,"1024"));
  }
 }
 @Test void presetsKeepCoverageAndManualChangeSelectsCustom(){for(Preset p:Preset.values()){var g=preset(p);assertEquals(112,g.integer(Key.DETAIL));assertEquals(2048,g.integer(Key.HORIZON));assertEquals(1,g.samples());assertEquals(Preset.CUSTOM,g.with(Key.VSYNC,"OFF").preset());}assertFalse(preset(Preset.LOW).on(Key.GI));assertTrue(preset(Preset.ULTRA).on(Key.GI));}
 @Test void atomicRoundTripAndRecovery()throws Exception {Path file=dir.resolve("graphics.properties");var g=preset(Preset.HIGH).with(Key.FRAME_CAP,"120");g.save(file);assertEquals(g,load(file).profile());Files.writeString(file,"version=2\nSCALE=NaN\n");assertFalse(load(file).warning().isEmpty());assertEquals(preset(Preset.BALANCED),load(file).profile());assertEquals(1,Files.list(dir).count());}
 @Test void migrationAndInvalidDraft(){var p=new Properties();p.setProperty("version","1");p.setProperty("renderScale","0.75");p.setProperty("taa","false");var g=parse(p);assertEquals("0.75",g.get(Key.SCALE));assertEquals("OFF",g.get(Key.AA));assertThrows(IllegalArgumentException.class,()->g.with(Key.SCALE,"Infinity"));assertThrows(IllegalArgumentException.class,()->g.with(Key.MIN_SCALE,"1").with(Key.MAX_SCALE,"0.5"));}
 @Test void aaAndCapabilitiesAreHonest(){var cap=new Capabilities(2,1024,1,List.of("1920x1080@60"));var wanted=preset(Preset.ULTRA).with(Key.AA,"MSAA4");var effective=wanted.effective(cap);assertEquals("MSAA2",effective.profile().get(Key.AA));assertEquals("MEDIUM",effective.profile().get(Key.SHADOWS));assertEquals("1",effective.profile().get(Key.ANISOTROPY));assertFalse(effective.reasons().isEmpty());assertEquals("TAA",wanted.with(Key.SCALE,"0.75").effective(cap).profile().get(Key.AA));assertEquals("TAA",wanted.with(Key.DYNAMIC,"ON").effective(cap).profile().get(Key.AA));assertEquals("WINDOWED",wanted.with(Key.DISPLAY_MODE,"FULLSCREEN").effective(cap).profile().get(Key.DISPLAY_MODE));}
 @Test void legacyFileMigrationDoesNotOverrideNewPreferences()throws Exception {
  Files.writeString(dir.resolve("rendering.properties"),"renderScale=0.65\nshadows=false\naa=bad\ntaa=false\nao=false\nexposure=0.1\noverviewHaze=NaN\ndynamicResolution=not-a-boolean\n");
  Path file=dir.resolve("graphics.properties");var migrated=load(file).profile();
  assertEquals(.65f,migrated.number(Key.SCALE));assertEquals("OFF",migrated.get(Key.SHADOWS));assertEquals("OFF",migrated.get(Key.AA));assertFalse(migrated.on(Key.AO));assertEquals(.1f,migrated.number(Key.EXPOSURE));assertEquals(1,migrated.number(Key.HAZE));assertFalse(migrated.on(Key.DYNAMIC));
  var saved=preset(Preset.HIGH).with(Key.SCALE,"0.85");saved.save(file);assertEquals(saved,load(file).profile());
  var rows=new Properties();rows.setProperty("particles","false");rows.setProperty("taa","false");var msaa=preset(Preset.BALANCED).with(Key.AA,"MSAA4");assertEquals("MSAA4",fromLegacy(msaa,rows).get(Key.AA));
 }
 @Test void legacyTogglesPreserveQualityAndRejectMalformedBooleans() {
  var base = preset(Preset.BALANCED);
  var rows = new Properties();
  rows.setProperty("shadows", "TRUE");
  rows.setProperty("taa", "1");
  assertSame(base, fromLegacy(base, rows));

  rows.setProperty("shadows", "true");
  rows.setProperty("taa", "true");
  var custom = base.with(Key.SHADOWS, "LOW").with(Key.AA, "MSAA2");
  var imported = fromLegacy(custom, rows);
  assertEquals("LOW", imported.get(Key.SHADOWS));
  assertEquals("TAA", imported.get(Key.AA));
  assertEquals("HIGH", fromLegacy(base.with(Key.SHADOWS, "OFF"), rows).get(Key.SHADOWS));
 }
 @Test void displayModeRequiresValidDimensionsAndRefresh() {
  var base = preset(Preset.BALANCED);
  for (String mode : List.of("320x240@30", "8192x8192@360", "1920x1080@144")) {
   assertEquals(mode, base.with(Key.RESOLUTION, mode).get(Key.RESOLUTION));
  }
  for (String mode : List.of("319x240@30", "320x239@30", "320x240@29", "8193x240@30",
          "320x8193@30", "320x240@361", "320x240", "320X240@30", "320x240@0300")) {
   assertThrows(IllegalArgumentException.class, () -> base.with(Key.RESOLUTION, mode), mode);
  }
 }

 @Test void customNumbersAreLimitedToContinuousSettings() {
  var base = preset(Preset.BALANCED);
  assertEquals(13.5f, base.with(Key.TARGET, "13.5").number(Key.TARGET));
  assertThrows(IllegalArgumentException.class, () -> base.with(Key.TARGET, "NaN"));
  assertThrows(IllegalArgumentException.class, () -> base.with(Key.EXPOSURE, "4.01"));
  assertThrows(IllegalArgumentException.class, () -> base.with(Key.ANISOTROPY, "3"));
 }
 @Test void simultaneousFallbacksPreserveRequestedSettingsAndReasonOrder() {
  var requested = preset(Preset.ULTRA).with(Key.AA, "MSAA4").with(Key.DYNAMIC, "ON")
          .with(Key.DISPLAY_MODE, "FULLSCREEN");
  var result = requested.effective(new Capabilities(1, 511, 7.5f, List.of()));

  assertEquals("MSAA4", requested.get(Key.AA));
  assertEquals("TAA", result.profile().get(Key.AA));
  assertEquals("OFF", result.profile().get(Key.SHADOWS));
  assertEquals("4", result.profile().get(Key.ANISOTROPY));
  assertEquals("WINDOWED", result.profile().get(Key.DISPLAY_MODE));
  assertEquals(List.of(
          "MSAA uses TAA with fractional scale or dynamic resolution.",
          "Shadow texture size exceeds the device limit.",
          "Anisotropy is limited by this device.",
          "Requested fullscreen mode is not supported; using windowed."), result.reasons());
 }
}
