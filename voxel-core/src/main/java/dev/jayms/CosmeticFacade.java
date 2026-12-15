package dev.jayms;

import dev.jayms.net.model.*;
import java.io.IOException;

/** Render-only colour companion. The 16³ model remains the only published definition. */
final class CosmeticFacade {
    private static final class Asset {
        static final String KEY=ModelGenerators.arcadeWindow().fingerprint();
    }

    static ModelDefinition select(ModelDefinition original,boolean enabled,long limit) throws IOException {
        if (!enabled || original.voxels().size()!=16
                || !original.fingerprint().equals(Asset.KEY)) return original;
        return checked(original,detail(original),limit);
    }

    static ModelDefinition checked(ModelDefinition original,ModelDefinition candidate,long limit) throws IOException {
        var base=original.voxels();
        var trim=candidate.voxels();
        if (base.size()!=16 || trim.size()!=32) return original;
        for (int z=0;z<32;z++) for (int y=0;y<32;y++) for (int x=0;x<32;x++)
            if ((trim.get(x,y,z)==0)!=(base.get(x/2,y/2,z/2)==0)) return original;
        return ModelMesher.preflight(trim).bytes()<=limit ? candidate : original;
    }

    private static ModelDefinition detail(ModelDefinition original) {
        var tree=new SparseVoxelOctree(32);
        for (int z=0;z<32;z++) for (int y=0;y<32;y++) for (int x=0;x<32;x++) {
            int color=original.voxels().get(x/2,y/2,z/2);
            if (color==0) continue;
            if (z==21 && (color==0xffaa4f37 || color==0xffbd6041)) {
                int joint=(x+(y/4)*4)&7;
                if ((y&3)==0 || joint==0) color=0xff67413a;
                else if ((y&3)==3) color=0xffd37a51;
            }
            if (z==23 && y>=6) {
                double angle=Math.atan2(y-17.5,x-15.5);
                if (y>=17 ? Math.abs(Math.sin(8*angle))<.3 : (y&3)==1) color=0xff885039;
            }
            if (z==25 && y==4) color=0xff9d5c39;
            if (z==19 && color==0xff215152) {
                if (x==14 || x==17 || y==17 || y==11) color=0xff57a797;
                if (x>=15 && x<=16 && (y==16 || y==10)) color=0xffffbd51;
            }
            tree.set(x,y,z,color);
        }
        return new ModelDefinition(original.name(),tree.freeze());
    }

    private CosmeticFacade() {}
}
