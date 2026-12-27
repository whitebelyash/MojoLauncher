package git.artdeell.mojo.modding.modplatforms.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kdt.mcgui.ProgressLayout;

import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;
import git.artdeell.mojo.downloader.Downloader;
import git.artdeell.mojo.downloader.TaskMetadata;
import git.artdeell.mojo.modding.modplatforms.models.ModDependency;
import git.artdeell.mojo.modding.modplatforms.models.ModDownload;
import git.artdeell.mojo.modding.modplatforms.models.ModSource;
import git.artdeell.mojo.tasks.mojson.mirrors.DownloadMirror;
import git.artdeell.mojo.modding.fabric.FabriclikeUtils;
import git.artdeell.mojo.modding.forge.ForgelikeUtils;
import git.artdeell.mojo.modding.lwjgl3ify.Lwjgl3ifyUtils;
import git.artdeell.mojo.modding.modplatforms.api.modloader.FabriclikeLoaderInstaller;
import git.artdeell.mojo.modding.modplatforms.api.modloader.ForgelikeLoaderInstaller;
import git.artdeell.mojo.modding.modplatforms.api.modloader.LoaderInstaller;
import git.artdeell.mojo.modding.modplatforms.api.modloader.Lwjgl3ifyLoaderInstaller;
import git.artdeell.mojo.modding.modplatforms.models.Constants;
import git.artdeell.mojo.modding.modplatforms.models.ModDetail;
import git.artdeell.mojo.modding.modplatforms.models.ModItem;
import git.artdeell.mojo.modding.modplatforms.models.ModrinthIndex;
import git.artdeell.mojo.modding.modplatforms.models.SearchFilters;
import git.artdeell.mojo.modding.modplatforms.models.SearchResult;
import git.artdeell.mojo.utils.FileUtils;
import git.artdeell.mojo.utils.GsonJsonUtils;
import git.artdeell.mojo.utils.ZipUtils;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipFile;

public class ModrinthApi implements ModdingApi {
    private final ApiHandler mApiHandler;
    public ModrinthApi(){
        mApiHandler = new ApiHandler("https://api.modrinth.com/v2");
    }

    @Override
    public SearchResult searchMod(SearchFilters searchFilters, SearchResult previousPageResult) {
        ModrinthSearchResult modrinthSearchResult = (ModrinthSearchResult) previousPageResult;

        // Fixes an issue where the offset being equal or greater than total_hits is ignored
        if (modrinthSearchResult != null && modrinthSearchResult.previousOffset >= modrinthSearchResult.totalResultCount) {
            ModrinthSearchResult emptyResult = new ModrinthSearchResult();
            emptyResult.results = new ModItem[0];
            emptyResult.totalResultCount = modrinthSearchResult.totalResultCount;
            emptyResult.previousOffset = modrinthSearchResult.previousOffset;
            return emptyResult;
        }


        // Build the facets filters
        HashMap<String, Object> params = new HashMap<>();
        StringBuilder facetString = new StringBuilder();
        facetString.append("[");
        facetString.append(String.format("[\"project_type:%s\"]", searchFilters.isModpack ? "modpack" : "mod"));
        if(searchFilters.mcVersion != null && !searchFilters.mcVersion.isEmpty())
            facetString.append(String.format(",[\"versions:%s\"]", searchFilters.mcVersion));
        String loader = searchFilters.modLoader;
        if (loader != null && !loader.isEmpty()) {
            // You should know that Quilt runs Fabric mods too so we kinda put fabric here too
            if (loader.equalsIgnoreCase("quilt")) {
                facetString.append(",[\"categories:quilt\",\"categories:fabric\"]");
            } else {
                facetString.append(String.format(",[\"categories:%s\"]", loader));
            }
        }
        facetString.append("]");
        params.put("facets", facetString.toString());
        params.put("query", searchFilters.name);
        params.put("limit", 50);
        params.put("index", "relevance");
        if(modrinthSearchResult != null)
            params.put("offset", modrinthSearchResult.previousOffset);

        JsonObject response = mApiHandler.get("search", params, JsonObject.class);
        if(response == null) return null;
        JsonArray responseHits = response.getAsJsonArray("hits");
        if(responseHits == null) return null;

        ArrayList<ModItem> itemList = new ArrayList<>(responseHits.size());
        for(JsonElement hitElement : responseHits) {
            JsonObject hit = GsonJsonUtils.getJsonObjectSafe(hitElement);
            if(hit == null) continue;
            String projectType = GsonJsonUtils.getStringSafe(hit, "project_type");
            itemList.add(new ModItem(
                    Constants.SOURCE_MODRINTH,
                    projectType != null && projectType.equals("modpack"),
                    GsonJsonUtils.getStringSafe(hit, "project_id"),
                    GsonJsonUtils.getStringSafe(hit, "title"),
                    GsonJsonUtils.getStringSafe(hit, "description"),
                    GsonJsonUtils.getStringSafe(hit, "icon_url")
            ));
        }
        ModItem[] items = itemList.toArray(new ModItem[0]);
        if(modrinthSearchResult == null) modrinthSearchResult = new ModrinthSearchResult();
        modrinthSearchResult.previousOffset += responseHits.size();
        modrinthSearchResult.results = items;
        modrinthSearchResult.totalResultCount = response.get("total_hits").getAsInt();
        return modrinthSearchResult;
    }

    private ModDependency[] parseDependencies(JsonObject version) {
        JsonArray dependenciesArray = GsonJsonUtils.getJsonArraySafe(version, "dependencies");
        if(dependenciesArray == null) return new ModDependency[0];
        ArrayList<ModDependency> dependencies = new ArrayList<>();
        for(JsonElement element : dependenciesArray) {
            JsonObject dependencyObject = GsonJsonUtils.getJsonObjectSafe(element);
            if(dependencyObject == null) continue;
            String dependencyType = GsonJsonUtils.getStringSafe(dependencyObject, "dependency_type");
            if(!"required".equals(dependencyType)) continue;
            String projectId = GsonJsonUtils.getStringSafe(dependencyObject, "project_id");
            String versionId = GsonJsonUtils.getStringSafe(dependencyObject, "version_id");
            if(projectId == null && versionId == null) continue;
            dependencies.add(new ModDependency(projectId, versionId, true));
        }
        return dependencies.toArray(new ModDependency[0]);
    }

    private ModDownload parseVersion(JsonObject version) {
        if(version == null) return null;
        String name = GsonJsonUtils.getStringSafe(version, "name");
        JsonArray gameVersionsArray = GsonJsonUtils.getJsonArraySafe(version, "game_versions");
        String mcName = null;
        if(gameVersionsArray != null && gameVersionsArray.size() > 0) {
            JsonElement firstGameVersion = gameVersionsArray.get(0);
            if(firstGameVersion != null && firstGameVersion.isJsonPrimitive()) {
                mcName = firstGameVersion.getAsString();
            }
        }
        JsonArray filesArray = GsonJsonUtils.getJsonArraySafe(version, "files");
        if(filesArray == null || filesArray.size() == 0) return null;
        JsonObject selectedFile = null;
        for(JsonElement fileElement : filesArray) {
            JsonObject fileObject = GsonJsonUtils.getJsonObjectSafe(fileElement);
            if(fileObject == null) continue;
            if(selectedFile == null) selectedFile = fileObject;
            JsonElement primary = GsonJsonUtils.getElementSafe(fileObject, "primary");
            if(primary != null && primary.isJsonPrimitive() && primary.getAsJsonPrimitive().isBoolean() &&
                    primary.getAsBoolean()) {
                selectedFile = fileObject;
                break;
            }
        }
        if(selectedFile == null) return null;
        String url = GsonJsonUtils.getStringSafe(selectedFile, "url");
        String filename = GsonJsonUtils.getStringSafe(selectedFile, "filename");
        if(url == null || filename == null) return null;
        JsonElement sizeElement = GsonJsonUtils.getElementSafe(selectedFile, "size");
        long filesize = sizeElement != null && sizeElement.isJsonPrimitive() ? sizeElement.getAsLong() : -1;
        String versionId = GsonJsonUtils.getStringSafe(version, "id");
        String[] gameVersions = gameVersionsArray != null ?
                Tools.GLOBAL_GSON.fromJson(gameVersionsArray, String[].class) : new String[0];
        JsonArray loadersArray = GsonJsonUtils.getJsonArraySafe(version, "loaders");
        String[] loaders = loadersArray != null ?
                Tools.GLOBAL_GSON.fromJson(loadersArray, String[].class) : new String[0];
        JsonObject hashesMap = GsonJsonUtils.getJsonObjectSafe(selectedFile, "hashes");
        String hash = hashesMap != null ? GsonJsonUtils.getStringSafe(hashesMap, "sha1") : null;
        ModDependency[] dependencies = parseDependencies(version);
        if(name == null) name = filename;
        return new ModDownload(name, mcName, url, hash, filename, versionId, filesize,
                gameVersions, loaders, dependencies);
    }

    private ModDownload[] parseVersions(JsonArray array) {
        ArrayList<ModDownload> downloads = new ArrayList<>(array.size());
        for(JsonElement element : array) {
            ModDownload download = parseVersion(GsonJsonUtils.getJsonObjectSafe(element));
            if(download != null) downloads.add(download);
        }
        return downloads.toArray(new ModDownload[0]);
    }

    private HashMap<String, Object> getVersionFilterParams(SearchFilters filters) {
        HashMap<String, Object> params = new HashMap<>();
        params.put("include_changelog", false);

        if (filters != null && filters.mcVersion != null && !filters.mcVersion.isEmpty()) {
            params.put("game_versions", Tools.GLOBAL_GSON.toJson(
                    Collections.singletonList(filters.mcVersion)));
        }

        if (filters != null && filters.modLoader != null && !filters.modLoader.isEmpty()) {
            ArrayList<String> loaders = new ArrayList<>();
            loaders.add(filters.modLoader);
            if (filters.modLoader.equalsIgnoreCase("quilt")) loaders.add("fabric");
            params.put("loaders", Tools.GLOBAL_GSON.toJson(loaders));
        }
        return params;
    }

    @Override
    public ModDownload[] getDownloads(ModSource item) {

        JsonArray response = mApiHandler.get(String.format("project/%s/version", item.id), JsonArray.class);
        if(response == null) return null;
        return parseVersions(response);
    }

    @Override
    public ModDownload[] getDownloads(ModSource item, SearchFilters filters) {
        JsonArray response = mApiHandler.get(
                String.format("project/%s/version", item.id), getVersionFilterParams(filters), JsonArray.class);
        if(response == null) return null;
        return parseVersions(response);
    }

    @Override
    public ModDownload resolveDependency(ModSource source, ModDependency dependency, SearchFilters filters) {
        if(dependency == null || !dependency.required) return null;
        if(dependency.versionId != null && !dependency.versionId.isEmpty()) {
            JsonObject response = mApiHandler.get(String.format("version/%s", dependency.versionId), JsonObject.class);
            return parseVersion(response);
        }
        if(dependency.projectId == null || dependency.projectId.isEmpty()) return null;
        JsonArray response = mApiHandler.get(String.format("project/%s/version", dependency.projectId),
                getVersionFilterParams(filters), JsonArray.class);
        if(response == null || response.size() == 0) return null;
        for(JsonElement element : response) {
            ModDownload download = parseVersion(GsonJsonUtils.getJsonObjectSafe(element));
            if(download != null && (filters == null || download.matches(filters.mcVersion, filters.modLoader))) {
                return download;
            }
        }
        return null;
    }

    @Override
    public LoaderInstaller installModpack(ModDetail modDetail, int selectedVersion) throws IOException{
        //TODO considering only modpacks for now
        return ModpackInstaller.downloadModpack(modDetail, selectedVersion, this::installMrpack);
    }

    public LoaderInstaller installLocalModpack(String modpackName, File modpackFile, String icon) throws IOException {
        return ModpackInstaller.installModpack(modpackName, modpackName, modpackFile, icon, this::installMrpack);
    }

    private static LoaderInstaller createInfo(ModrinthIndex modrinthIndex, File installDestination) throws IOException {
        if(modrinthIndex == null) return null;
        Map<String, String> dependencies = modrinthIndex.dependencies;
        String mcVersion = dependencies.get("minecraft");
        if(mcVersion == null) return null;
        String modLoaderVersion;
        if((modLoaderVersion = dependencies.get("forge")) != null) {
            return new ForgelikeLoaderInstaller(ForgelikeUtils.FORGE_UTILS, mcVersion, modLoaderVersion);
        } else if((modLoaderVersion = dependencies.get("fabric-loader")) != null) {
            return new FabriclikeLoaderInstaller(FabriclikeUtils.FABRIC_UTILS, mcVersion, modLoaderVersion);
        } else if((modLoaderVersion = dependencies.get("quilt-loader")) != null) {
            return new FabriclikeLoaderInstaller(FabriclikeUtils.QUILT_UTILS, mcVersion, modLoaderVersion);
        } else if((modLoaderVersion = dependencies.get("neoforge")) != null) {
            return new ForgelikeLoaderInstaller(ForgelikeUtils.NEOFORGE_UTILS, mcVersion, modLoaderVersion);
        } else if(dependencies.size() == 1) {
            // "Vanilla" pack. Possibly GT:NH, let's try to detect lwjgl3ify
            File lwjgl3ifyJar = Lwjgl3ifyUtils.detectLwjgl3ifyJar(installDestination);
            if(lwjgl3ifyJar != null) return new Lwjgl3ifyLoaderInstaller(lwjgl3ifyJar, mcVersion);
        }

        return null;
    }

    private LoaderInstaller installMrpack(File mrpackFile, File instanceDestination) throws IOException {
        try (ZipFile modpackZipFile = new ZipFile(mrpackFile)){
            ModrinthIndex modrinthIndex = Tools.GLOBAL_GSON.fromJson(
                    Tools.read(ZipUtils.getEntryStream(modpackZipFile, "modrinth.index.json")),
                    ModrinthIndex.class);
            try {
                new ModrinthDownloader().startDownloads(modrinthIndex.files, instanceDestination);
            }catch (InterruptedException e) {
                throw new IOException("NIY: InterruptedException", e);
            }
            ProgressLayout.setProgress(ProgressLayout.INSTALL_MODPACK, 0, R.string.modpack_download_applying_overrides, 1, 2);
            ZipUtils.zipExtract(modpackZipFile, "overrides/", instanceDestination);
            ProgressLayout.setProgress(ProgressLayout.INSTALL_MODPACK, 50, R.string.modpack_download_applying_overrides, 2, 2);
            ZipUtils.zipExtract(modpackZipFile, "client-overrides/", instanceDestination);
            return createInfo(modrinthIndex, instanceDestination);
        }
    }

    class ModrinthSearchResult extends SearchResult {
        int previousOffset;
    }

    static class ModrinthDownloader extends Downloader {
        public ModrinthDownloader() {
            super(ProgressLayout.INSTALL_MODPACK);
        }

        protected void startDownloads(ModrinthIndex.ModrinthIndexFile[] indexFiles, File instanceDestination) throws IOException, InterruptedException {
            String absoluteInstancePath = instanceDestination.getAbsolutePath();
            ArrayList<TaskMetadata> taskMetadatas = new ArrayList<>(indexFiles.length);
            for(ModrinthIndex.ModrinthIndexFile file : indexFiles) {
                File targetPath = new File(instanceDestination, file.path);
                if(!targetPath.getAbsolutePath().startsWith(absoluteInstancePath)) throw new IOException("Bad path!");
                FileUtils.ensureParentDirectory(targetPath);
                taskMetadatas.add(new TaskMetadata(
                        targetPath, new URL(file.downloads[0]), // TODO source selection
                        file.fileSize, file.hashes.sha1,
                        DownloadMirror.DOWNLOAD_CLASS_NONE
                ));
            }
            runDownloads(taskMetadatas);
        }
    }
}
