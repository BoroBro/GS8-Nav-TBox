package com.gs8.navtbox;

import java.util.*;

/**
 * Распознаватель панели манёвров Yango по скриншоту (CV, чистый Java — без Android-зависимостей
 * в ядре). Вход: ARGB int[] + ширина/высота. Шаблоны — 100x100 бинарные маски (грузятся из assets
 * в ScreenNavReader и передаются сюда).
 *
 * Порт проверен 1:1 против Python-эталона на реальных кадрах с бокса
 * (right/left/straight/полосы, дистанция, единица, лимит).
 */
public class NavVision {
    static final int N = 100;

    /** имя манёвра -> код иконки приборки (MeterController MapIcon). */
    static final Map<String,Integer> NAV = new HashMap<>();
    static {
        NAV.put("straight",5); NAV.put("slight_left",6); NAV.put("slight_right",4);
        NAV.put("left",7); NAV.put("right",3); NAV.put("hard_left",8); NAV.put("hard_right",2);
        NAV.put("uturn_left",9); NAV.put("uturn_right",1); NAV.put("round",99); NAV.put("finish",30);
        NAV.put("merge",5); NAV.put("fork_left",6); NAV.put("fork_right",4);
        NAV.put("exit_left",7); NAV.put("exit_right",3);
        NAV.put("board_ferry",0); NAV.put("leave_ferry",0); NAV.put("icon_panorama",0);
        // иконки полос (шаблоны lane__lane_*): раньше этих имён тут не было -> tbt=0 -> на HUD расстояние без значка
        NAV.put("lane_straight",5);
        NAV.put("lane_left45",6);  NAV.put("lane_left90",7);  NAV.put("lane_left135",8);  NAV.put("lane_left180",9);
        NAV.put("lane_right45",4); NAV.put("lane_right90",3); NAV.put("lane_right135",2); NAV.put("lane_right180",1);
    }

    public static final class Tmpl { public String name; public boolean[][] m; public Tmpl(String n,boolean[][] mm){name=n;m=mm;} }
    static final class Comp { int x,y,w,h,area,label; int dig=-1; double ds=0; int base(){return y+h;} }

    /** Результат распознавания кадра. */
    public static final class Result {
        public String type="?", maneuver="?", distNum="", distUnit="?", limit="?", conf="";
        public int tbt=0; public int panelW=0, panelH=0;
        public boolean ok(){ return !type.equals("?") && !type.equals("no panel")
                && !type.equals("no main blue") && !type.equals("no glyphs") && !type.equals("unknown"); }
        /** дистанция в метрах (-1 если не прочитана). */
        public int distMeters(){
            if(distNum.isEmpty()) return -1;
            try{ double v=Double.parseDouble(distNum); return (int)Math.round("km".equals(distUnit)? v*1000.0 : v); }
            catch(Exception e){ return -1; }
        }
        public int limitKmh(){ try{ return Integer.parseInt(limit); }catch(Exception e){ return -1; } }
        @Override public String toString(){
            return String.format(Locale.US,"panel=%dx%d type=%s maneuver=%s tbt=%d dist='%s %s' limit=%s %s",
                panelW,panelH,type,maneuver,tbt,distNum,distUnit,limit,conf);
        }
    }

    // ---- HSV (как в OpenCV: H[0,180], S,V[0,255]) ----
    static int[] hsv(int argb){
        int r=(argb>>16)&255, g=(argb>>8)&255, b=argb&255;
        int mx=Math.max(r,Math.max(g,b)), mn=Math.min(r,Math.min(g,b));
        int v=mx, s = mx==0?0:(int)Math.round((mx-mn)*255.0/mx);
        double h;
        if(mx==mn) h=0;
        else if(mx==r) h=60*(((g-b)/(double)(mx-mn))%6);
        else if(mx==g) h=60*((b-r)/(double)(mx-mn)+2);
        else           h=60*((r-g)/(double)(mx-mn)+4);
        if(h<0) h+=360;
        return new int[]{(int)Math.round(h/2.0), s, v};
    }
    static boolean blue(int[] c){ return c[0]>=100&&c[0]<=128 && c[1]>=120 && c[2]>=120; }
    static boolean blueBright(int[] c){ return c[0]>=100&&c[0]<=128 && c[1]>=120 && c[2]>=205; }
    static boolean white(int[] c){ return c[2]>=200 && c[1]<=65; }
    static boolean red(int[] c){ return (c[0]<=8||c[0]>=170) && c[1]>=120 && c[2]>=120; }

    static byte[] dilate(byte[] m,int w,int h,int it){
        for(int k=0;k<it;k++){ byte[] o=new byte[m.length];
            for(int y=0;y<h;y++)for(int x=0;x<w;x++){ if(m[y*w+x]!=0){o[y*w+x]=1;continue;}
                boolean on=false; for(int dy=-1;dy<=1&&!on;dy++)for(int dx=-1;dx<=1;dx++){int ny=y+dy,nx=x+dx; if(nx>=0&&nx<w&&ny>=0&&ny<h&&m[ny*w+nx]!=0){on=true;break;}}
                o[y*w+x]=(byte)(on?1:0);} m=o;} return m;
    }
    static byte[] erode(byte[] m,int w,int h,int it){
        for(int k=0;k<it;k++){ byte[] o=new byte[m.length];
            for(int y=0;y<h;y++)for(int x=0;x<w;x++){ if(m[y*w+x]==0){o[y*w+x]=0;continue;}
                boolean all=true; for(int dy=-1;dy<=1&&all;dy++)for(int dx=-1;dx<=1;dx++){int ny=y+dy,nx=x+dx; if(nx<0||nx>=w||ny<0||ny>=h||m[ny*w+nx]==0){all=false;break;}}
                o[y*w+x]=(byte)(all?1:0);} m=o;} return m;
    }

    static List<Comp> cc(byte[] m,int w,int h,int[] labels,int minArea){
        Arrays.fill(labels,0); List<Comp> out=new ArrayList<>(); int next=1; int[] stack=new int[w*h];
        for(int i=0;i<w*h;i++){
            if(m[i]==0||labels[i]!=0) continue;
            int sp=0; stack[sp++]=i; labels[i]=next;
            int minx=w,maxx=0,miny=h,maxy=0,area=0;
            while(sp>0){ int p=stack[--sp]; int px=p%w, py=p/w; area++;
                if(px<minx)minx=px; if(px>maxx)maxx=px; if(py<miny)miny=py; if(py>maxy)maxy=py;
                for(int dy=-1;dy<=1;dy++)for(int dx=-1;dx<=1;dx++){ if(dx==0&&dy==0)continue;
                    int nx=px+dx, ny=py+dy; if(nx<0||nx>=w||ny<0||ny>=h)continue; int np=ny*w+nx;
                    if(m[np]!=0&&labels[np]==0){labels[np]=next; stack[sp++]=np;} } }
            if(area>=minArea){ Comp c=new Comp(); c.x=minx;c.y=miny;c.w=maxx-minx+1;c.h=maxy-miny+1;c.area=area;c.label=next; out.add(c); }
            next++;
        }
        return out;
    }

    static boolean[][] normComp(int[] labels,int w,int h,int lab){
        int minx=w,maxx=-1,miny=h,maxy=-1;
        for(int y=0;y<h;y++)for(int x=0;x<w;x++) if(labels[y*w+x]==lab){ if(x<minx)minx=x;if(x>maxx)maxx=x;if(y<miny)miny=y;if(y>maxy)maxy=y; }
        if(maxx<0) return null;
        int cw=maxx-minx+1, ch=maxy-miny+1; boolean[][] crop=new boolean[ch][cw];
        for(int y=0;y<ch;y++)for(int x=0;x<cw;x++) crop[y][x]=labels[(miny+y)*w+(minx+x)]==lab;
        return normCrop(crop);
    }
    static boolean[][] normCrop(boolean[][] crop){
        int ch=crop.length, cw=crop[0].length; int s=Math.max(ch,cw); int p=Math.max(1,(int)(s*0.12));
        int S=s+2*p; boolean[][] canv=new boolean[S][S];
        int oy=p+(s-ch)/2, ox=p+(s-cw)/2;
        for(int y=0;y<ch;y++)for(int x=0;x<cw;x++) if(crop[y][x]) canv[oy+y][ox+x]=true;
        return resizeArea(canv,N);
    }
    static boolean[][] resizeArea(boolean[][] src,int size){
        int H=src.length, W=src[0].length; boolean[][] out=new boolean[size][size];
        for(int i=0;i<size;i++)for(int j=0;j<size;j++){
            int y0=i*H/size, y1=Math.max(y0+1,(i+1)*H/size), x0=j*W/size, x1=Math.max(x0+1,(j+1)*W/size);
            int on=0,tot=0; for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++){tot++; if(src[y][x])on++;}
            out[i][j]= tot>0 && on*2>tot;
        }
        return out;
    }
    static double iou(boolean[][] a,boolean[][] b){
        int inter=0,uni=0; for(int y=0;y<N;y++)for(int x=0;x<N;x++){ boolean A=a[y][x],B=b[y][x]; if(A||B)uni++; if(A&&B)inter++; }
        return uni==0?0:(double)inter/uni;
    }
    static boolean[][] scaleNearest(boolean[][] m,int s){
        boolean[][] o=new boolean[s][s]; for(int y=0;y<s;y++)for(int x=0;x<s;x++){int sy=y*N/s, sx=x*N/s; o[y][x]=m[Math.min(N-1,sy)][Math.min(N-1,sx)];} return o;
    }
    static final double[] SCALES={0.9,1.0,1.1};
    static double matchBest(boolean[][] live,boolean[][] tmpl){
        double best=0;
        for(double sc:SCALES){ int s=(int)Math.round(N*sc); boolean[][] t=scaleNearest(tmpl,s);
            for(int dx=-8;dx<=8;dx+=8)for(int dy=-8;dy<=8;dy+=8){
                boolean[][] c=new boolean[N][N]; int oy=(N-s)/2+dy, ox=(N-s)/2+dx;
                for(int y=0;y<s;y++){int ty=oy+y; if(ty<0||ty>=N)continue; for(int x=0;x<s;x++){int tx=ox+x; if(tx<0||tx>=N)continue; if(t[y][x])c[ty][tx]=true;}}
                double v=iou(live,c); if(v>best)best=v;
            } }
        return best;
    }
    static int[] digitScore(boolean[][] live, boolean[][][] digM, boolean[][][] digB){
        int bd=-1; double bs=0;
        for(int d=0;d<10;d++){ double v=Math.max(matchBest(live,digM[d]),matchBest(live,digB[d])); if(v>bs){bs=v;bd=d;} }
        return new int[]{bd,(int)Math.round(bs*1000)};
    }

    /** Основной разбор кадра. */
    /** Читать ли знак ограничения скорости в правой верхней части экрана (по умолчанию выкл. с 3.17). */
    public static volatile boolean READ_LIMIT=false;
    /** Зона экрана, в которой ищется панель манёвров: левые 42% по ширине, верхние 45% по высоте. */
    public static final double ZONE_W=0.42, ZONE_H=0.45;

    public static Result recognize(int[] px,int w,int h,
            List<Tmpl> arrows,List<Tmpl> lanes,boolean[][][] digM,boolean[][][] digB,
            boolean[][] unitM_m,boolean[][] unitM_km,boolean[][] unitB_m,boolean[][] unitB_km){
        Result res=new Result();
        int rw=(int)(w*ZONE_W), rh=(int)(h*ZONE_H);
        byte[] bmask=new byte[rw*rh];
        for(int y=0;y<rh;y++)for(int x=0;x<rw;x++){ if(blue(hsv(px[y*w+x]))) bmask[y*rw+x]=1; }
        bmask=erode(dilate(bmask,rw,rh,7),rw,rh,7);
        int[] blab=new int[rw*rh]; List<Comp> bc=cc(bmask,rw,rh,blab,1);
        if(bc.isEmpty()){res.type="no panel";return res;}
        Comp panel=bc.get(0); for(Comp c:bc) if(c.area>panel.area) panel=c;
        int px0=panel.x,py0=panel.y,pw=panel.w,ph=panel.h; res.panelW=pw; res.panelH=ph;

        double mx=0; double[] rowsum=new double[ph];
        for(int y=0;y<ph;y++){ double s=0; for(int x=0;x<pw;x++){ if(blueBright(hsv(px[(py0+y)*w+(px0+x)]))) s++; } rowsum[y]=s; if(s>mx)mx=s; }
        int ylo=ph,yhi=0; for(int y=0;y<ph;y++) if(rowsum[y]>0.22*mx){ if(y<ylo)ylo=y; if(y>yhi)yhi=y; }
        if(yhi<ylo){res.type="no main blue";return res;}

        byte[] wmask=new byte[pw*ph];
        for(int y=ylo;y<=yhi;y++)for(int x=0;x<pw;x++){ if(white(hsv(px[(py0+y)*w+(px0+x)]))) wmask[y*pw+x]=1; }
        int[] wlab=new int[pw*ph]; List<Comp> comps=cc(wmask,pw,ph,wlab,71);
        if(comps.isEmpty()){res.type="no glyphs";return res;}

        Map<Integer,boolean[][]> norms=new HashMap<>();
        for(Comp c:comps){ boolean[][] nm=normComp(wlab,pw,ph,c.label); norms.put(c.label,nm);
            int[] ds=digitScore(nm,digM,digB); c.dig=ds[0]; c.ds=ds[1]/1000.0; }

        List<Comp> dcand=new ArrayList<>(); for(Comp c:comps) if(c.ds>0.72) dcand.add(c);
        List<Comp> digs=new ArrayList<>(); List<Comp> unitComps=new ArrayList<>();
        StringBuilder num=new StringBuilder(); String unit="?";
        if(!dcand.isEmpty()){
            int dh=0; for(Comp c:dcand) dh=Math.max(dh,c.h);
            final int fdh=dh; List<Comp> tall=new ArrayList<>(); for(Comp c:dcand) if(c.h>=0.72*fdh) tall.add(c);
            int base=0; for(Comp c:tall) base=Math.max(base,c.base());
            final int fb=base;
            for(Comp c:tall) if(Math.abs(c.base()-fb)<0.3*fdh) digs.add(c);
            digs.sort(Comparator.comparingInt(a->a.x));
            // десятичный разделитель: мелкий значок между цифрами у базовой линии (раньше терялся: «2,3 км» читалось как 23 км)
            for(int i=0;i<digs.size();i++){
                Comp c=digs.get(i); num.append(c.dig);
                if(i+1<digs.size()){
                    int gx0=c.x+c.w, gx1=digs.get(i+1).x;
                    if(gx1-gx0>=2){
                        int y0=Math.max(0,(int)(fb-0.3*fdh)), y1=Math.min(ph-1,(int)(fb+0.12*fdh)), cnt=0;
                        for(int yy=y0;yy<=y1;yy++) for(int xx=Math.max(0,gx0);xx<Math.min(pw,gx1);xx++) if(wmask[yy*pw+xx]==1) cnt++;
                        if(cnt>=3) num.append('.');
                    }
                }
            }
            if(!digs.isEmpty()){
                Comp last=digs.get(digs.size()-1); int dright=last.x+last.w;
                for(Comp c:comps){ if(digs.contains(c))continue; if(c.x>dright-8 && c.h<0.72*dh && Math.abs(c.base()-base)<0.55*dh) unitComps.add(c); }
                if(!unitComps.isEmpty()){
                    boolean[][] u=unionNorm(wlab,pw,ph,unitComps);
                    double m_=Math.max(matchBest(u,unitM_m),matchBest(u,unitB_m));
                    double km_=Math.max(matchBest(u,unitM_km),matchBest(u,unitB_km));
                    unit = m_>=km_?"m":"km";
                }
            }
        }
        res.distNum=num.toString(); res.distUnit=unit;

        List<Comp> glyphs=new ArrayList<>();
        for(Comp c:comps){ if(digs.contains(c)||unitComps.contains(c))continue; glyphs.add(c); }
        glyphs.sort(Comparator.comparingInt(a->a.x));
        int dtop=ph; int digH=0; for(Comp c:digs){ dtop=Math.min(dtop,c.y); digH=Math.max(digH,c.h); }
        final int fdtop=dtop, fdigH=digH;
        List<Comp> above=new ArrayList<>(); for(Comp c:glyphs) if(c.base()<=fdtop+0.15*fdigH) above.add(c);

        if(above.size()>=2){
            res.type="lane"; above.sort(Comparator.comparingInt(a->a.x));
            List<String> ln=new ArrayList<>();
            for(Comp g:above){ boolean[][] gm=norms.get(g.label); String best="?"; double bv=0;
                for(Tmpl t:lanes){ double v=matchBest(gm,t.m); if(v>bv){bv=v;best=t.name;} } ln.add(best); }
            String man="straight"; for(String x:ln) if((x.contains("left")||x.contains("right"))&&!x.contains("straight")&&!x.contains("shift")) man=x;
            res.maneuver=man; res.tbt=NAV.getOrDefault(man,0); res.conf="lanes="+ln;
        } else if(!glyphs.isEmpty()){
            res.type="simple"; Comp g=glyphs.get(0); for(Comp c:glyphs) if(c.area>g.area) g=c;
            boolean[][] gm=norms.get(g.label);
            double b1=0,b2=0; String n1="?",n2="?";
            for(Tmpl t:arrows){ double v=matchBest(gm,t.m); if(v>b1){b2=b1;n2=n1;b1=v;n1=t.name;} else if(v>b2){b2=v;n2=t.name;} }
            // значок из нескольких частей (флаг финиша: древко + клетки) распадается на компоненты, и «крупнейшая» — не весь значок.
            // Пробуем и объединение всех компонентов слева от цифр; берём лучшее совпадение.
            if(glyphs.size()>=2){
                int dx0=Integer.MAX_VALUE; for(Comp c:digs) dx0=Math.min(dx0,c.x);
                List<Comp> left=new ArrayList<>(); for(Comp c:glyphs) if(c.x+c.w<=dx0+2) left.add(c);
                if(left.size()>=2){
                    boolean[][] um=unionNorm(wlab,pw,ph,left);
                    double u1=0,u2=0; String m1="?",m2="?";
                    for(Tmpl t:arrows){ double v=matchBest(um,t.m); if(v>u1){u2=u1;m2=m1;u1=v;m1=t.name;} else if(v>u2){u2=v;m2=t.name;} }
                    // флаг финиша — единственный значок из нескольких разрозненных частей: если по объединению он лучший, берём его
                    if(u1>b1+0.02 || ("finish".equals(m1) && left.size()>=3)){ b1=u1;n1=m1;b2=u2;n2=m2; }
                }
            }
            res.maneuver=n1; res.tbt=NAV.getOrDefault(n1,0); res.conf=String.format(Locale.US,"%.2f/%s %.2f",b1,n2,b2);
        } else res.type="unknown";

        // v3.17: чтение лимита скорости (readLimit) отключено по умолчанию — на HUD он не передаётся, экран читаем только в зоне манёвров
        if(READ_LIMIT) res.limit=readLimit(px,w,h,digM,digB);
        return res;
    }

    static boolean[][] unionNorm(int[] labels,int w,int h,List<Comp> cs){
        int minx=w,maxx=-1,miny=h,maxy=-1; Set<Integer> labs=new HashSet<>(); for(Comp c:cs)labs.add(c.label);
        for(int y=0;y<h;y++)for(int x=0;x<w;x++) if(labs.contains(labels[y*w+x])){ if(x<minx)minx=x;if(x>maxx)maxx=x;if(y<miny)miny=y;if(y>maxy)maxy=y; }
        int cw=maxx-minx+1, ch=maxy-miny+1; boolean[][] crop=new boolean[ch][cw];
        for(int y=0;y<ch;y++)for(int x=0;x<cw;x++) crop[y][x]=labs.contains(labels[(miny+y)*w+(minx+x)]);
        return normCrop(crop);
    }

    static String readLimit(int[] px,int w,int h,boolean[][][] digM,boolean[][][] digB){
        int x0=(int)(w*0.45), x1=(int)(w*0.80), y1=(int)(h*0.22);
        int lrw=x1-x0, lrh=y1;
        byte[] rm=new byte[lrw*lrh]; for(int y=0;y<lrh;y++)for(int x=0;x<lrw;x++){ if(red(hsv(px[y*w+(x0+x)]))) rm[y*lrw+x]=1; }
        rm=erode(dilate(rm,lrw,lrh,2),lrw,lrh,2);
        int[] rl=new int[lrw*lrh]; List<Comp> rc=cc(rm,lrw,lrh,rl,1); if(rc.isEmpty())return "?";
        Comp ring=rc.get(0); for(Comp c:rc) if(c.area>ring.area) ring=c;
        int ins=(int)(ring.w*0.22); int sx=x0+ring.x+ins, sy=ring.y+ins, sw=ring.w-2*ins, sh=ring.h-2*ins;
        if(sw<=0||sh<=0)return "?";
        byte[] dk=new byte[sw*sh];
        for(int y=0;y<sh;y++)for(int x=0;x<sw;x++){ int[] hv=hsv(px[(sy+y)*w+(sx+x)]); if(hv[2]<=110) dk[y*sw+x]=1; }
        int[] dl=new int[sw*sh]; List<Comp> dc=cc(dk,sw,sh,dl,41); if(dc.isEmpty())return "?";
        dc.sort(Comparator.comparingInt(a->a.x)); int hm=0; for(Comp c:dc) hm=Math.max(hm,c.h);
        StringBuilder s=new StringBuilder();
        for(Comp c:dc){ if(c.h<hm*0.5)continue; boolean[][] nm=normComp(dl,sw,sh,c.label); int[] ds=digitScore(nm,digM,digB); s.append(ds[0]); }
        return s.length()>0?s.toString():"?";
    }
}
