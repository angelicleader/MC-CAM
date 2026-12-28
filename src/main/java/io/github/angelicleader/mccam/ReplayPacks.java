package io.github.angelicleader.mccam;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.FilePackResources;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** Only reference packs already accepted by this client. Never download URLs from a scene. */
final class ReplayPacks {
    private static final Pattern REF=Pattern.compile("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}/[a-f0-9]{40}");
    private static final Path GAME=FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
    private static final Path DOWNLOADS=GAME.resolve("downloads");
    private static final Path CACHE=GAME.resolve("mccam-cache");
    private final List<UUID> mounted=new ArrayList<>();

    static List<String> active(Minecraft mc) {
        Set<String> packs=new LinkedHashSet<>();
        mc.getResourceManager().listPacks().forEach(pack->{
            if(packs.size()>=32 || !(pack instanceof FilePackResources file))return;
            Path path=file.zipFileAccess.file.toPath().toAbsolutePath().normalize();
            if(!path.startsWith(DOWNLOADS))return;
            String ref=DOWNLOADS.relativize(path).toString().replace('\\','/');
            if(REF.matcher(ref).matches()) packs.add(ref);
        });
        return List.copyOf(packs);
    }

    private static boolean present(Path root,String ref) {
        if(!REF.matcher(ref).matches())return false;
        Path path=root.resolve(ref);
        return Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path.getParent())
                && !Files.isSymbolicLink(root);
    }

    // Runs on the scene writer. Keep a single local copy when Minecraft evicts an old download.
    static void retain(String ref) {
        if(!present(DOWNLOADS,ref) || present(CACHE,ref))return;
        Path dest=CACHE.resolve(ref);
        if(Files.isSymbolicLink(CACHE)||Files.isSymbolicLink(dest.getParent()))return;
        try {
            Files.createDirectories(dest.getParent());
            Path tmp=Files.createTempFile(dest.getParent(),"pack-",".part");
            try {
                Files.copy(DOWNLOADS.resolve(ref),tmp,StandardCopyOption.REPLACE_EXISTING);
                Files.move(tmp,dest);
            } finally {Files.deleteIfExists(tmp);}
        } catch(IOException e) {McCam.LOG.warn("Cannot retain cached pack",e);}
    }

    // Explicit recovery for old scenes, selected by the user in the library.
    static List<String> previous(Path scene) {
        try(var stream=Files.find(DOWNLOADS,2,(p,a)->a.isRegularFile())) {
            long end=Files.getLastModifiedTime(scene).toMillis();
            long newest=-1;
            String found=null;
            for(var it=stream.iterator();it.hasNext();) {
                Path p=it.next();
                String key=DOWNLOADS.relativize(p).toString().replace('\\','/');
                if(!present(DOWNLOADS,key))continue;
                long modified=Files.getLastModifiedTime(p).toMillis();
                if(modified<=end && modified>newest){found=key;newest=modified;}
            }
            if(found!=null)return List.of(found);
        } catch(IOException | java.io.UncheckedIOException e){McCam.LOG.debug("No server packs",e);}
        return List.of();
    }

    boolean mount(Minecraft mc,List<String> refs) {
        var source=mc.getDownloadedPackSource();
        for(String ref:refs) {
            Path path=present(CACHE,ref)?CACHE.resolve(ref):present(DOWNLOADS,ref)?DOWNLOADS.resolve(ref):null;
            if(path==null)continue;
            if(mounted.isEmpty())source.configureForLocalWorld();
            UUID id=UUID.randomUUID();
            mounted.add(id);
            source.pushLocalPack(id,path);
        }
        return mounted.size()==refs.size();
    }

    void unmount(Minecraft mc) {
        for(UUID id:mounted)mc.getDownloadedPackSource().popPack(id);
        mounted.clear();
    }
}
