package git.artdeell.mojo.modding.modplatforms.api;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kdt.mcgui.ProgressLayout;

import git.artdeell.mojo.Tools;
import git.artdeell.mojo.downloader.AcquireableTaskMetadata;
import git.artdeell.mojo.downloader.Downloader;
import git.artdeell.mojo.modding.modplatforms.models.ModSource;
import git.artdeell.mojo.tasks.mojson.mirrors.DownloadMirror;
import git.artdeell.mojo.modding.fabric.FabriclikeUtils;
import git.artdeell.mojo.modding.forge.ForgelikeUtils;
import git.artdeell.mojo.modding.modplatforms.api.modloader.FabriclikeLoaderInstaller;
import git.artdeell.mojo.modding.modplatforms.api.modloader.ForgelikeLoaderInstaller;
import git.artdeell.mojo.modding.modplatforms.api.modloader.LoaderInstaller;
import git.artdeell.mojo.modding.modplatforms.models.Constants;
import git.artdeell.mojo.modding.modplatforms.models.CurseManifest;
import git.artdeell.mojo.modding.modplatforms.models.ModDependency;
import git.artdeell.mojo.modding.modplatforms.models.ModDetail;
import git.artdeell.mojo.modding.modplatforms.models.ModDownload;
import git.artdeell.mojo.modding.modplatforms.models.ModItem;
import git.artdeell.mojo.modding.modplatforms.models.SearchFilters;
import git.artdeell.mojo.modding.modplatforms.models.SearchResult;
import git.artdeell.mojo.utils.FileUtils;
import git.artdeell.mojo.utils.GsonJsonUtils;
import git.artdeell.mojo.utils.ZipUtils;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

public class CurseforgeApi implements ModdingApi {
    private static final Pattern sMcVersionPattern = Pattern.compile("([0-9]+)\\.([0-9]+)\\.?([0-9]+)?");
    private static final int ALGO_SHA_1 = 1;
    // Stolen from
    // https://github.com/AnzhiZhang/CurseForgeModpackDownloader/blob/6cb3f428459f0cc8f444d16e54aea4cd1186fd7b/utils/requester.py#L93
    private static final int CURSEFORGE_MC_GAME_ID = 432;
    private static final int CURSEFORGE_MODPACK_CLASS_ID = 4471;
    // https://api.curseforge.com/v1/categories?gameId=432 and search for "Mods" (case-sensitive)
    private static final int CURSEFORGE_MOD_CLASS_ID = 6;
    private static final int CURSEFORGE_SORT_RELEVANCY = 1;
    private static final int CURSEFORGE_PAGINATION_SIZE = 50;
    private static final int CURSEFORGE_PAGINATION_END_REACHED = -1;
    private static final int CURSEFORGE_PAGINATION_ERROR = -2;

    // Mod loader magic constants (idk if they're correct)
    private static final int CURSEFORGE_LOADER_FORGE = 1;
    private static final int CURSEFORGE_LOADER_FABRIC = 4;
    private static final int CURSEFORGE_LOADER_QUILT = 5;
    private static final int CURSEFORGE_LOADER_NEOFORGE = 6;
    private static final int CURSEFORGE_RELATION_REQUIRED = 3;

    private static int getModLoaderType(String modLoader) {
        if (modLoader == null) return 0;
        switch (modLoader.toLowerCase(Locale.ROOT)) {
            case "forge": return CURSEFORGE_LOADER_FORGE;
            case "fabric": return CURSEFORGE_LOADER_FABRIC;
            case "quilt": return CURSEFORGE_LOADER_QUILT;
            case "neoforge": return CURSEFORGE_LOADER_NEOFORGE;
            default: return 0;
        }
    }

    private final ApiHandler mApiHandler;
    public CurseforgeApi(String apiKey) {
        mApiHandler = new ApiHandler("https://api.curseforge.com/v1", apiKey);
    }

    @Override
    public SearchResult searchMod(SearchFilters searchFilters, SearchResult previousPageResult) {
        CurseforgeSearchResult curseforgeSearchResult = (CurseforgeSearchResult) previousPageResult;

        HashMap<String, Object> params = new HashMap<>();
        params.put("gameId", CURSEFORGE_MC_GAME_ID);
        params.put("classId", searchFilters.isModpack ? CURSEFORGE_MODPACK_CLASS_ID : CURSEFORGE_MOD_CLASS_ID);
        params.put("searchFilter", searchFilters.name);
        params.put("sortField", CURSEFORGE_SORT_RELEVANCY);
        params.put("sortOrder", "desc");
        if(searchFilters.mcVersion != null && !searchFilters.mcVersion.isEmpty())
            params.put("gameVersion", searchFilters.mcVersion);
        if(previousPageResult != null)
            params.put("index", curseforgeSearchResult.previousOffset);

        JsonObject response = mApiHandler.get("mods/search", params, JsonObject.class);
        if(response == null) return null;
        JsonArray dataArray = response.getAsJsonArray("data");
        if(dataArray == null) return null;
        JsonObject paginationInfo = response.getAsJsonObject("pagination");
        ArrayList<ModItem> modItemList = new ArrayList<>(dataArray.size());
        for(int i = 0; i < dataArray.size(); i++) {
            JsonObject dataElement = GsonJsonUtils.getJsonObjectSafe(dataArray.get(i));
            if(dataElement == null) continue;
            JsonElement allowModDistribution = GsonJsonUtils.getElementSafe(dataElement, "allowModDistribution");
            if(allowModDistribution != null && allowModDistribution.isJsonPrimitive() &&
                    allowModDistribution.getAsJsonPrimitive().isBoolean() && !allowModDistribution.getAsBoolean()) {
                String skippedName = GsonJsonUtils.getStringSafe(dataElement, "name");
                Log.i("CurseforgeApi", "Skipping item " + skippedName + " because curseforge sucks");
                continue;
            }
            String modId = GsonJsonUtils.getStringSafe(dataElement, "id");
            if(modId == null) continue;
            JsonObject logo = GsonJsonUtils.getJsonObjectSafe(dataElement, "logo");
            String iconUrl = logo != null ? GsonJsonUtils.getStringSafe(logo, "thumbnailUrl") : null;
            ModItem modItem = new ModItem(Constants.SOURCE_CURSEFORGE,
                    searchFilters.isModpack,
                    modId,
                    GsonJsonUtils.getStringSafe(dataElement, "name"),
                    GsonJsonUtils.getStringSafe(dataElement, "summary"),
                    iconUrl);
            modItemList.add(modItem);
        }
        if(curseforgeSearchResult == null) curseforgeSearchResult = new CurseforgeSearchResult();
        curseforgeSearchResult.results = modItemList.toArray(new ModItem[0]);
        curseforgeSearchResult.totalResultCount = paginationInfo.get("totalCount").getAsInt();
        curseforgeSearchResult.previousOffset += dataArray.size();
        return curseforgeSearchResult;

    }

    @Override
    public ModDownload[] getDownloads(ModSource source) {
        return getDownloads(source, null);
    }

    @Override
    public ModDownload[] getDownloads(ModSource item, SearchFilters filters) {
        ArrayList<JsonObject> allModDetails = new ArrayList<>();
        int index = 0;
        while(index != CURSEFORGE_PAGINATION_END_REACHED &&
                index != CURSEFORGE_PAGINATION_ERROR) {
            index = getPaginatedDetails(allModDetails, index, item.id, filters);
        }
        if(index == CURSEFORGE_PAGINATION_ERROR) return null;
        ArrayList<ModDownload> downloads = new ArrayList<>(allModDetails.size());
        for(JsonObject modDetail : allModDetails) {
            ModDownload download = parseDownload(modDetail);
            if(download != null) downloads.add(download);
        }
        return downloads.toArray(new ModDownload[0]);
    }

    private ModDependency[] parseDependencies(JsonObject modDetail) {
        JsonArray dependenciesArray = GsonJsonUtils.getJsonArraySafe(modDetail, "dependencies");
        if(dependenciesArray == null) return new ModDependency[0];
        ArrayList<ModDependency> dependencies = new ArrayList<>();
        for(JsonElement element : dependenciesArray) {
            JsonObject dependencyObject = GsonJsonUtils.getJsonObjectSafe(element);
            if(dependencyObject == null) continue;
            int relationType = GsonJsonUtils.getIntSafe(dependencyObject, "relationType", -1);
            if(relationType != CURSEFORGE_RELATION_REQUIRED) continue;
            JsonElement modIdElement = GsonJsonUtils.getElementSafe(dependencyObject, "modId");
            if(modIdElement == null || !modIdElement.isJsonPrimitive()) continue;
            String projectId;
            try {
                projectId = modIdElement.getAsString();
            }catch(RuntimeException e) {
                continue;
            }
            dependencies.add(new ModDependency(projectId, null, true));
        }
        return dependencies.toArray(new ModDependency[0]);
    }

    private ModDownload parseDownload(JsonObject modDetail) {
        String versionName = GsonJsonUtils.getStringSafe(modDetail, "displayName");
        String downloadUrl = GsonJsonUtils.getStringSafe(modDetail, "downloadUrl");
        String fileName = GsonJsonUtils.getStringSafe(modDetail, "fileName");
        String versionId = GsonJsonUtils.getStringSafe(modDetail, "id");
        if(downloadUrl == null || fileName == null) return null;
        if(versionName == null) versionName = fileName;
        JsonElement fileLengthElement = GsonJsonUtils.getElementSafe(modDetail, "fileLength");
        long fileSize = fileLengthElement != null && fileLengthElement.isJsonPrimitive() ?
                fileLengthElement.getAsLong() : -1;

        String mcVersion = null;
        ArrayList<String> gameVersionList = new ArrayList<>();
        ArrayList<String> loaderList = new ArrayList<>();
        JsonArray gameVersions = GsonJsonUtils.getJsonArraySafe(modDetail, "gameVersions");
        if(gameVersions != null) {
            for(JsonElement jsonElement : gameVersions) {
                if(jsonElement == null || !jsonElement.isJsonPrimitive()) continue;
                String gameVersion = jsonElement.getAsString();
                if(sMcVersionPattern.matcher(gameVersion).matches()) {
                    gameVersionList.add(gameVersion);
                    if(mcVersion == null) mcVersion = gameVersion;
                } else loaderList.add(gameVersion);
            }
        }

        String hash = getSha1FromModData(modDetail);
        ModDependency[] dependencies = parseDependencies(modDetail);
        return new ModDownload(versionName, mcVersion, downloadUrl, hash, fileName, versionId, fileSize,
                gameVersionList.toArray(new String[0]), loaderList.toArray(new String[0]), dependencies);
    }

    @Override
    public ModDownload resolveDependency(ModSource source, ModDependency dependency, SearchFilters filters) {
        if(dependency == null || !dependency.required ||
                dependency.projectId == null || dependency.projectId.isEmpty()) return null;
        HashMap<String, Object> params = new HashMap<>();
        params.put("index", 0);
        params.put("pageSize", CURSEFORGE_PAGINATION_SIZE);
        addFilterParams(params, filters);
        JsonObject response = mApiHandler.get("mods/" + dependency.projectId + "/files", params, JsonObject.class);
        JsonArray data = GsonJsonUtils.getJsonArraySafe(response, "data");
        if(data == null) return null;
        for(JsonElement element : data) {
            JsonObject fileInfo = GsonJsonUtils.getJsonObjectSafe(element);
            if(fileInfo == null) continue;
            JsonElement isServerPack = GsonJsonUtils.getElementSafe(fileInfo, "isServerPack");
            if(isServerPack != null && isServerPack.isJsonPrimitive() &&
                    isServerPack.getAsJsonPrimitive().isBoolean() && isServerPack.getAsBoolean()) continue;
            ModDownload download = parseDownload(fileInfo);
            if(download == null) continue;
            if(filters != null && !download.matches(filters.mcVersion, filters.modLoader)) continue;
            return download;
        }
        return null;
    }

    @Override
    public LoaderInstaller installModpack(ModDetail modDetail, int selectedVersion) throws IOException{
        return ModpackInstaller.downloadModpack(modDetail, selectedVersion, this::installCurseforgeZip);
    }

    public LoaderInstaller installLocalModpack(String modpackName, File modpackFile, String icon) throws IOException {
        return ModpackInstaller.installModpack(modpackName, modpackName, modpackFile, icon, this::installCurseforgeZip);
    }

    private static void addFilterParams(HashMap<String, Object> params, SearchFilters filters) {
        if(filters == null) return;
        if (filters.mcVersion != null && !filters.mcVersion.isEmpty()) {
            params.put("gameVersion", filters.mcVersion);
        }
        int loaderType = getModLoaderType(filters.modLoader);
        // Can't use quilt or fabric for CF. CF sucks.
        if(loaderType != 0 && loaderType != CURSEFORGE_LOADER_QUILT) {
            params.put("modLoaderType", loaderType);
        }
    }

    private int getPaginatedDetails(ArrayList<JsonObject> objectList, int index, String modId, SearchFilters filters) {
        HashMap<String, Object> params = new HashMap<>();
        params.put("index", index);
        params.put("pageSize", CURSEFORGE_PAGINATION_SIZE);
        addFilterParams(params, filters);

        JsonObject response = mApiHandler.get("mods/"+modId+"/files", params, JsonObject.class);
        JsonArray data = GsonJsonUtils.getJsonArraySafe(response, "data");
        if(data == null) return CURSEFORGE_PAGINATION_ERROR;
        for(int i = 0; i < data.size(); i++) {
            JsonObject fileInfo = GsonJsonUtils.getJsonObjectSafe(data.get(i));
            if(fileInfo == null) continue;
            JsonElement isServerPack = GsonJsonUtils.getElementSafe(fileInfo, "isServerPack");
            if(isServerPack != null && isServerPack.isJsonPrimitive() &&
                    isServerPack.getAsJsonPrimitive().isBoolean() && isServerPack.getAsBoolean()) continue;
            objectList.add(fileInfo);
        }
        if(data.size() < CURSEFORGE_PAGINATION_SIZE) {
            return CURSEFORGE_PAGINATION_END_REACHED; // we read the remainder! yay!
        }
        return index + data.size();
    }

    private LoaderInstaller installCurseforgeZip(File zipFile, File instanceDestination) throws IOException {
        try (ZipFile modpackZipFile = new ZipFile(zipFile)){
            CurseManifest curseManifest = Tools.GLOBAL_GSON.fromJson(
                    Tools.read(ZipUtils.getEntryStream(modpackZipFile, "manifest.json")),
                    CurseManifest.class);
            if(!verifyManifest(curseManifest)) {
                Log.i("CurseforgeApi","manifest verification failed");
                return null;
            }
            try {
                new CurseDownloader().start(curseManifest, instanceDestination);
            }catch (InterruptedException e) {
                throw new IOException("NIY: InterruptedException", e);
            }
            String overridesDir = "overrides";
            if(curseManifest.overrides != null) overridesDir = curseManifest.overrides;
            ZipUtils.zipExtract(modpackZipFile, overridesDir, instanceDestination);
            return createInfo(curseManifest.minecraft);
        }
    }

    private LoaderInstaller createInfo(CurseManifest.CurseMinecraft minecraft) {
        CurseManifest.CurseModLoader primaryModLoader = null;
        for(CurseManifest.CurseModLoader modLoader : minecraft.modLoaders) {
            if(modLoader.primary) {
                primaryModLoader = modLoader;
                break;
            }
        }
        if(primaryModLoader == null) primaryModLoader = minecraft.modLoaders[0];
        String modLoaderId = primaryModLoader.id;
        int dashIndex = modLoaderId.indexOf('-');
        String modLoaderName = modLoaderId.substring(0, dashIndex);
        String modLoaderVersion = modLoaderId.substring(dashIndex+1);
        Log.i("CurseforgeApi", modLoaderId + " " + modLoaderName + " "+modLoaderVersion);
        LoaderInstaller loaderInstaller;
        switch (modLoaderName) {
            case "forge":
                return new ForgelikeLoaderInstaller(ForgelikeUtils.FORGE_UTILS, minecraft.version, modLoaderVersion);
            case "fabric":
                return new FabriclikeLoaderInstaller(FabriclikeUtils.FABRIC_UTILS, minecraft.version, modLoaderVersion);
            case "neoforge":
                return new ForgelikeLoaderInstaller(ForgelikeUtils.NEOFORGE_UTILS, minecraft.version, modLoaderVersion);
            default:
                return null;
            //TODO: Quilt is also Forge? How does that work?
        }
    }

    private String getDownloadUrl(JsonObject fileMetadata) throws IOException {
        if(fileMetadata.get("modId").isJsonNull() || fileMetadata.get("id").isJsonNull()) throw new IOException("Bad metadata schema!");
        long projectID = fileMetadata.get("modId").getAsLong();
        long fileID = fileMetadata.get("id").getAsLong();

        // First try the official api endpoint
        JsonObject response = mApiHandler.get("mods/"+projectID+"/files/"+fileID+"/download-url", JsonObject.class);
        if (response != null && !response.get("data").isJsonNull())
            return response.get("data").getAsString();

        // Otherwise, fallback to building an edge link
        return String.format("https://edge.forgecdn.net/files/%s/%s/%s", fileID/1000, fileID % 1000, fileMetadata.get("fileName").getAsString());
    }

    private void checkRequiredFileFields(JsonObject fileMetadata) throws IOException {
        if(fileMetadata == null || fileMetadata.isJsonNull()) throw new IOException("File metadata is null!");
        boolean hasProjectId = fileMetadata.has("modId");
        boolean hasFileId = fileMetadata.has("id");
        boolean hasLength = fileMetadata.has("fileLength");
        if(!hasProjectId || !hasFileId || !hasLength) {
            StringBuilder builder = new StringBuilder().append("File metadata is mising the following fields:");
            if(!hasProjectId) builder.append(" modId");
            if(!hasFileId) builder.append(" id");
            if(!hasLength) builder.append(" fileLength");
            throw new IOException(builder.toString());
        }
    }

    private @Nullable JsonObject getFile(long projectID, long fileID) {
        JsonObject response = mApiHandler.get("mods/"+projectID+"/files/"+fileID, JsonObject.class);
        return GsonJsonUtils.getJsonObjectSafe(response, "data");
    }

    private String getSha1FromModData(@NonNull JsonObject object) {
        JsonArray hashes = GsonJsonUtils.getJsonArraySafe(object, "hashes");
        if(hashes == null) return null;
        for (JsonElement jsonElement : hashes) {
            // The sha1 = 1; md5 = 2;
            JsonObject jsonObject = GsonJsonUtils.getJsonObjectSafe(jsonElement);
            if(GsonJsonUtils.getIntSafe(
                    jsonObject,
                    "algo",
                    -1) == ALGO_SHA_1) {
                return GsonJsonUtils.getStringSafe(jsonObject, "value");
            }
        }
        return null;
    }

    private boolean verifyManifest(CurseManifest manifest) {
        if(!"minecraftModpack".equals(manifest.manifestType)) return false;
        if(manifest.manifestVersion != 1) return false;
        if(manifest.minecraft == null) return false;
        if(manifest.minecraft.version == null) return false;
        if(manifest.minecraft.modLoaders == null) return false;
        return manifest.minecraft.modLoaders.length >= 1;
    }

    static class CurseforgeSearchResult extends SearchResult {
        int previousOffset;
    }

    class CurseDownloader extends Downloader {

        public CurseDownloader() {
            super(ProgressLayout.INSTALL_MODPACK);
        }

        public void start(CurseManifest curseManifest, File instanceDestination) throws IOException, InterruptedException {
            ArrayList<AcquireableTaskMetadata> taskMetadatas = new ArrayList<>(curseManifest.files.length);
            for(final CurseManifest.CurseFile file : curseManifest.files) {
                taskMetadatas.add(new CurseTaskMetadata(file, instanceDestination));
            }
            runDownloads(taskMetadatas);
        }
    }

    class CurseTaskMetadata extends AcquireableTaskMetadata {
        private final CurseManifest.CurseFile mFile;
        private final File mInstanceDestination;

        public CurseTaskMetadata(CurseManifest.CurseFile mFile, File mInstanceDestination) {
            super(DownloadMirror.DOWNLOAD_CLASS_METADATA);
            this.mFile = mFile;
            this.mInstanceDestination = mInstanceDestination;
        }

        @Override
        public void acquireMetadata() throws IOException {
            JsonObject fileMetadata = getFile(mFile.projectID, mFile.fileID);
            checkRequiredFileFields(fileMetadata);
            String url = getDownloadUrl(fileMetadata);
            this.url = new URL(url);
            this.path = new File(mInstanceDestination, "mods/"+ URLDecoder.decode(FileUtils.getFileName(url),"UTF-8"));
            FileUtils.ensureParentDirectorySilently(this.path);
            this.sha1Hash = getSha1FromModData(fileMetadata);
            this.size = fileMetadata.get("fileLength").getAsLong();
        }
    }
}
