package com.udprdp.codecprobe;

import android.content.Context;
import android.opengl.GLES20;
import android.opengl.EGL14;
import android.opengl.EGLExt;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.EGLContext;
import android.view.Surface;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.SystemClock;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Real-time 3D city drive; identical time-based scene in every diagnostic slot. */
public final class GameStressView extends GLSurfaceView {
    private final City city=new City();
    public GameStressView(Context context){this(context,false);}
    public void setDynamic(boolean enabled){city.dynamic=enabled;}
    public void setVbvTransitions(boolean enabled){city.vbvTransitions=enabled;}
    GameStressView(Context context,boolean directEligible){
        super(context);
        setEGLContextClientVersion(2);
        if(directEligible)setEGLConfigChooser((egl,display)->{
            // Preserve the original RGBA/depth requirements; request Android
            // recordable support first for the direct encoder surface.
            for(boolean recordable:new boolean[]{true,false}){
                int[] attrs=recordable?
                    new int[]{0x3024,8,0x3023,8,0x3022,8,0x3021,8,0x3025,16,0x3026,0,0x3033,4,0x3040,4,0x3142,1,0x3038}:
                    new int[]{0x3024,8,0x3023,8,0x3022,8,0x3021,8,0x3025,16,0x3026,0,0x3033,4,0x3040,4,0x3038};
                int[] n=new int[1];
                if(!egl.eglChooseConfig(display,attrs,null,0,n)||n[0]==0)continue;
                EGLConfig[] configs=new EGLConfig[n[0]];
                if(!egl.eglChooseConfig(display,attrs,configs,configs.length,n))continue;
                for(int i=0;i<n[0];i++){
                    EGLConfig config=configs[i];int[] value=new int[1];boolean match=true;
                    for(int attr:new int[]{0x3024,0x3023,0x3022,0x3021}){
                        if(!egl.eglGetConfigAttrib(display,config,attr,value)||value[0]!=8){match=false;break;}
                    }
                    if(match){city.configRecordable=recordable;return config;}
                }
            }
            throw new IllegalArgumentException("No compatible RGBA8888 EGL configuration");
        });
        else setEGLConfigChooser(8,8,8,8,16,0);
        setRenderer(city);
        setRenderMode(RENDERMODE_CONTINUOUSLY);
    }
    // EGL surface creation and destruction stay on the existing GL thread.
    boolean directTarget(Surface target,int w,int h) throws InterruptedException {
        CountDownLatch finished=new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean ok=new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        queueEvent(()->{try{
            if(cancelled.get())return;
            city.detachDirect();
            if(target==null){ok.set(true);return;}
            if(city.attachDirect(target,w,h)){if(cancelled.get())city.detachDirect();else ok.set(true);}
        }catch(RuntimeException e){city.directError=e.toString();}finally{finished.countDown();}});
        if(!finished.await(2,TimeUnit.SECONDS)){cancelled.set(true);throw new IllegalStateException("GL direct target transition timed out");}
        return ok.get();
    }
    String directError(){return city.directError;}
    String directSample(){return "directSwaps="+city.directSwaps.getAndSet(0)+" directSwapMaxUs="+city.directMaxUs.getAndSet(0)+" recordableConfigRequested="+city.configRecordable;}
    private static final class City implements Renderer {
        private EGLDisplay directDisplay=EGL14.EGL_NO_DISPLAY;
        private EGLSurface directSurface=EGL14.EGL_NO_SURFACE;
        private int directW,directH,screenW,screenH;
        volatile String directError;
        volatile boolean configRecordable;
        final AtomicLong directSwaps=new AtomicLong(),directMaxUs=new AtomicLong();
        boolean attachDirect(Surface target,int w,int h){
            directError=null;directSwaps.set(0);directMaxUs.set(0);
            EGLDisplay d=EGL14.eglGetCurrentDisplay();EGLContext c=EGL14.eglGetCurrentContext();
            int[] id=new int[1],num=new int[1];
            android.opengl.EGLConfig[] configs=new android.opengl.EGLConfig[1];
            if(d.equals(EGL14.EGL_NO_DISPLAY)||c.equals(EGL14.EGL_NO_CONTEXT)||!EGL14.eglQueryContext(d,c,EGL14.EGL_CONFIG_ID,id,0)||
                !EGL14.eglChooseConfig(d,new int[]{EGL14.EGL_CONFIG_ID,id[0],EGL14.EGL_NONE},0,configs,0,1,num,0)||num[0]==0){
                directError="No current compatible EGL configuration";return false;
            }
            EGLSurface targetSurface=EGL14.eglCreateWindowSurface(d,configs[0],target,new int[]{EGL14.EGL_NONE},0);
            if(targetSurface.equals(EGL14.EGL_NO_SURFACE)){directError="eglCreateWindowSurface error="+EGL14.eglGetError();return false;}
            directDisplay=d;directSurface=targetSurface;directW=w;directH=h;return true;
        }
        void detachDirect(){
            if(!directSurface.equals(EGL14.EGL_NO_SURFACE))EGL14.eglDestroySurface(directDisplay,directSurface);
            directSurface=EGL14.EGL_NO_SURFACE;directDisplay=EGL14.EGL_NO_DISPLAY;
        }
        private static final String VERTEX=
            "attribute vec3 aPos; attribute vec3 aNormal; attribute vec2 aUv;"+
            "uniform mat4 uVp; uniform vec3 uCenter,uScale;"+
            "varying mediump vec3 vWorld,vNormal; varying mediump vec2 vUv;"+
            "void main(){vWorld=aPos*uScale+uCenter;vNormal=normalize(aNormal/uScale);vUv=aUv;gl_Position=uVp*vec4(vWorld,1.0);}";
        private static final String FRAGMENT=
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n"+
            "varying mediump vec3 vWorld,vNormal; varying mediump vec2 vUv;"+
            "uniform vec3 uColor,uEye; uniform float uTime,uAlpha; uniform sampler2D uTex;"+
            "void main(){vec3 n=normalize(vNormal);vec3 eye=normalize(uEye-vWorld);"+
            "vec2 uv=vUv*vec2(3.0,4.0);vec3 tex=texture2D(uTex,uv).rgb;"+
            "vec3 detail=texture2D(uTex,uv*2.7).rgb;"+
            "float bump=texture2D(uTex,uv+vec2(0.002,0.0)).r-texture2D(uTex,uv-vec2(0.002,0.0)).r;"+
            "n=normalize(n+vec3(bump*0.42,0.0,bump*0.32));"+
            "vec3 albedo=uColor*(0.35+0.65*tex)*(0.65+0.35*detail);"+
            "vec3 sun=normalize(vec3(-0.45,0.8,0.3));float lit=0.28+0.85*max(dot(n,sun),0.0);"+
            "vec3 light=vec3(6.0*sin(uTime*0.8),3.0,-12.0+8.0*cos(uTime*0.6))-vWorld;"+
            "float d=max(length(light),0.1);vec3 l=light/d;"+
            "float spec=pow(max(dot(n,normalize(l+eye)),0.0),24.0);"+
            "vec3 c=albedo*lit+(albedo*max(dot(n,l),0.0)+vec3(spec))*vec3(1.0,0.72,0.35)*15.0/(1.0+d*d);"+
            "for(int i=0;i<11;i++){float k=float(i);vec3 p=vec3(11.0*sin(uTime*0.23+k*2.1),2.5+k*0.4,-8.0-k*23.0+9.0*cos(uTime*0.4+k))-vWorld;"+
            "float r=max(length(p),0.1);vec3 dir=p/r;float diffuse=max(dot(n,dir),0.0);"+
            "float gloss=pow(max(dot(n,normalize(dir+eye)),0.0),18.0+20.0*detail.r);"+
            "vec3 hue=vec3(0.5+0.5*sin(k+1.0),0.55+0.45*cos(k),0.8);"+
            "c+=(albedo*diffuse+vec3(gloss)*0.55)*hue*22.0/(1.0+r*r);}"+
            "float fresnel=pow(1.0-max(dot(n,eye),0.0),4.0);"+
            "c+=vec3(0.12,0.19,0.29)*fresnel*(0.35+detail.r);"+
            "float fog=clamp(length(vWorld-uEye)/155.0,0.0,0.85);"+
            "gl_FragColor=vec4(mix(c,vec3(0.13,0.20,0.29),fog),uAlpha);}";
        private static final int CUBE_VERTICES=36, ROUND_LAT=44, ROUND_LON=46, ROUND_VERTICES=ROUND_LAT*ROUND_LON*6;
        private final FloatBuffer vertices=mesh();
        private int drawCalls,triangles;
        private final float[] projection=new float[16],view=new float[16],vp=new float[16];
        private int program,pos,normal,uv,center,scale,color,eye,time,matrix,alpha;
        private boolean ready;
        volatile boolean dynamic=false,vbvTransitions=false;
        @Override public void onSurfaceCreated(GL10 unused,EGLConfig config){
            try{
                if(!directSurface.equals(EGL14.EGL_NO_SURFACE)){detachDirect();directError="GL context recreated";}
                int v=shader(GLES20.GL_VERTEX_SHADER,VERTEX),f=shader(GLES20.GL_FRAGMENT_SHADER,FRAGMENT);
                program=GLES20.glCreateProgram();GLES20.glAttachShader(program,v);GLES20.glAttachShader(program,f);
                GLES20.glLinkProgram(program);int[] ok=new int[1];
                GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,ok,0);
                if(ok[0]==0)throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
                GLES20.glDeleteShader(v);GLES20.glDeleteShader(f);
                GLES20.glUseProgram(program);
                pos=GLES20.glGetAttribLocation(program,"aPos");normal=GLES20.glGetAttribLocation(program,"aNormal");uv=GLES20.glGetAttribLocation(program,"aUv");
                center=uniform("uCenter");scale=uniform("uScale");color=uniform("uColor");eye=uniform("uEye");time=uniform("uTime");matrix=uniform("uVp");alpha=uniform("uAlpha");
                int[] vbo=new int[1];GLES20.glGenBuffers(1,vbo,0);
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER,vbo[0]);
                vertices.position(0);GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER,vertices.remaining()*4,vertices,GLES20.GL_STATIC_DRAW);
                GLES20.glVertexAttribPointer(pos,3,GLES20.GL_FLOAT,false,32,0);
                GLES20.glVertexAttribPointer(normal,3,GLES20.GL_FLOAT,false,32,12);
                GLES20.glVertexAttribPointer(uv,2,GLES20.GL_FLOAT,false,32,24);
                GLES20.glEnableVertexAttribArray(pos);GLES20.glEnableVertexAttribArray(normal);GLES20.glEnableVertexAttribArray(uv);
                int[] texture=new int[1];GLES20.glGenTextures(1,texture,0);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture[0]);
                final int texSize=2048;
                ByteBuffer pixels=ByteBuffer.allocateDirect(texSize*texSize*4);int seed=17;
                for(int y=0;y<texSize;y++)for(int x=0;x<texSize;x++){
                    seed=seed*1664525+1013904223;int noise=(seed>>>26)&63;
                    boolean window=x%128>12&&x%128<112&&y%128>16&&y%128<104;
                    int grain=((x*7+y*11)^(x*y))&31;
                    int c=(window?125:48)+noise+grain;
                    pixels.put((byte)c).put((byte)(c*9/10)).put((byte)Math.min(255,c+18)).put((byte)255);
                }
                pixels.flip();
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_RGBA,texSize,texSize,0,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,pixels);
                GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR_MIPMAP_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);
                GLES20.glUniform1i(uniform("uTex"),0);
                GLES20.glEnable(GLES20.GL_DEPTH_TEST);
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA,GLES20.GL_ONE_MINUS_SRC_ALPHA);
                SourceGameClock.renderer=GLES20.glGetString(GLES20.GL_RENDERER);
                GLES20.glClearColor(0.13f,0.20f,0.29f,1f);
                if(GLES20.glGetError()!=GLES20.GL_NO_ERROR)throw new IllegalStateException("GL initialization");
                ready=true;
            }catch(RuntimeException e){ready=false;SourceGameClock.failure=e.toString();}
        }
        private int uniform(String name){return GLES20.glGetUniformLocation(program,name);}
        private static int shader(int type,String source){
            int s=GLES20.glCreateShader(type);GLES20.glShaderSource(s,source);GLES20.glCompileShader(s);
            int[] ok=new int[1];GLES20.glGetShaderiv(s,GLES20.GL_COMPILE_STATUS,ok,0);
            if(ok[0]==0)throw new IllegalStateException(GLES20.glGetShaderInfoLog(s));
            return s;
        }
        @Override public void onSurfaceChanged(GL10 unused,int w,int h){
            screenW=w;screenH=h;GLES20.glViewport(0,0,w,h);SourceGameClock.viewport=w+"x"+h;
            Matrix.perspectiveM(projection,0,66f,w/(float)Math.max(1,h),0.15f,180f);
        }
        @Override public void onDrawFrame(GL10 unused){
            if(!ready)return;
            if(directSurface.equals(EGL14.EGL_NO_SURFACE)){renderFrame();return;}
            EGLContext context=EGL14.eglGetCurrentContext();
            EGLSurface screenDraw=EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW),screenRead=EGL14.eglGetCurrentSurface(EGL14.EGL_READ);
            if(!EGL14.eglMakeCurrent(directDisplay,directSurface,directSurface,context)){
                directError="eglMakeCurrent error="+EGL14.eglGetError();detachDirect();renderFrame();return;
            }
            boolean restored=false;
            try{
                GLES20.glViewport(0,0,directW,directH);
                Matrix.perspectiveM(projection,0,66f,directW/(float)Math.max(1,directH),0.15f,180f);
                long pts=System.nanoTime();
                renderFrame();
                long before=System.nanoTime();
                if(!EGLExt.eglPresentationTimeANDROID(directDisplay,directSurface,pts)||!EGL14.eglSwapBuffers(directDisplay,directSurface))
                    directError="EGL direct presentation/swap error="+EGL14.eglGetError();
                else {directSwaps.incrementAndGet();directMaxUs.accumulateAndGet((System.nanoTime()-before)/1000,Math::max);}
            }catch(RuntimeException e){directError=e.toString();}
            finally{
                restored=EGL14.eglMakeCurrent(directDisplay,screenDraw,screenRead,context);
                if(restored){GLES20.glViewport(0,0,screenW,screenH);Matrix.perspectiveM(projection,0,66f,screenW/(float)Math.max(1,screenH),0.15f,180f);}
                else {ready=false;SourceGameClock.failure="EGL restore screen failed";}
            }
            if(directError!=null&&restored)detachDirect();
        }
        private void renderFrame(){
            if(!ready)return;
            try{
                long phaseMs=SourceGameClock.phaseMs(SystemClock.elapsedRealtime());
                float raw=phaseMs/1000f;
                int vbvPhase=vbvTransitions?SourceGameClock.vbvPhase(phaseMs):-1;
                if(vbvPhase==1||vbvPhase==5){
                    // A fixed menu-like field, no moving geometry or per-frame texture upload.
                    GLES20.glClearColor(0.055f,0.075f,0.10f,1f);
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT|GLES20.GL_DEPTH_BUFFER_BIT);
                    GLES20.glClearColor(0.13f,0.20f,0.29f,1f);
                    SourceGameClock.drawCalls=SourceGameClock.triangles=0;
                    SourceGameClock.frame(System.nanoTime());return;
                }
                float cycle=raw%20f;
                // Same heavy mesh/lighting; repeat static -> normal -> fast motion
                // with a deterministic camera cut, not extra GPU geometry.
                float t=dynamic?(raw-cycle)*1.755f+(cycle<3f?0f:cycle<10f?(cycle-3f)*1.3f:9.1f+(cycle-10f)*2.6f):raw;
                if(vbvPhase==2)t=45f+(raw-20f)*1.3f;
                else if(vbvPhase==3)t=58f+(raw-30f)*2.6f;
                else if(vbvPhase==4)t=(raw<45f?120f:190f)+(raw%5f)*1.3f;
                else if(vbvPhase==6)t=255f+(raw-55f)*2.6f;
                float ex=3.0f*(float)Math.sin(t*0.53),ey=3.1f+0.65f*(float)Math.sin(t*1.7);
                float cut=dynamic&&cycle>=10f&&cycle<12f?22f:0f;
                if(vbvPhase==2||vbvPhase==6)cut=22f;
                else if(vbvPhase==3)cut=22f*(float)Math.sin((raw-30f)*5f);
                else if(vbvPhase==4)cut=raw<45f?-28f:28f;
                Matrix.setLookAtM(view,0,ex,ey,4,ex+9f*(float)Math.sin(t*0.9)+cut,1.6f,-19,0,1,0);
                Matrix.multiplyMM(vp,0,projection,0,view,0);
                drawCalls=triangles=0;
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT|GLES20.GL_DEPTH_BUFFER_BIT);
                GLES20.glUniform1f(alpha,1f);
                GLES20.glUniformMatrix4fv(matrix,1,false,vp,0);GLES20.glUniform3f(eye,ex,ey,4);GLES20.glUniform1f(time,t);
                float travel=t*19f+12f*(float)Math.sin(t*0.65);
                box(0,-0.3f,-75,45,0.3f,95,0.24f,0.27f,0.31f);
                for(int i=0;i<24;i++){
                    float z=12f-((i*7.5f+travel)%180f);
                    box(0,0.015f,z,0.095f,0.015f,1.7f,0.93f,0.78f,0.30f);
                    for(int side=-1;side<=1;side+=2){
                        float x=side*12f,h=3.5f+((i*17+(side+1)*7)%11)*0.85f;
                        box(x,h,z,4.1f,h,3.8f,0.42f+i%3*0.15f,0.57f,0.68f);
                        box(x,h*2+0.45f,z,3.4f,0.45f,3.1f,0.58f,0.62f,0.71f);
                        box(side*22f,h+3,z,4.8f,h+3,4f,0.48f,0.52f,0.64f);
                        box(side*6.8f,1.9f,z,0.12f,1.9f,0.12f,0.42f,0.44f,0.48f);
                        box(side*6.8f,3.9f,z,0.42f,0.13f,0.3f,1f,0.81f,0.4f);
                        box(side*8f,0.19f,z,1.1f,0.19f,4.5f,0.48f,0.49f,0.51f);
                        // Detailed facades, balconies and street vegetation.
                        for(int floor=1;floor<=4;floor++){
                            box(x-side*4.15f,h*floor*0.4f,z,0.20f,0.12f,3.8f,0.73f,0.71f,0.64f);
                            for(int pane=-1;pane<=1;pane++)box(x-side*4.23f,h*floor*0.4f+0.5f,z+pane*2.1f,0.08f,0.44f,0.65f,0.29f,0.52f,0.74f);
                        }
                        box(side*9.5f,1.35f,z+2f,0.17f,1.35f,0.17f,0.34f,0.23f,0.16f);
                        for(int leaf=0;leaf<3;leaf++)round(side*9.5f+(leaf-1)*0.55f+0.12f*(float)Math.sin(t+i),2.8f+leaf*0.45f,z+2f,1.15f,1.4f,1.1f,0.17f,0.45f+leaf*0.08f,0.22f);
                    }
                }
                // Independent moving vehicles: update transforms, multiple meshes per vehicle.
                for(int i=0;i<56;i++){
                    float z=10f-((i*3.1f+t*(5f+(i%5)*2f))%174f);
                    float x=(i%2==0?-1:1)*(2.2f+(i%3)*1.3f)+0.4f*(float)Math.sin(t*1.4+i);
                    float red=0.25f+(i%4)*0.19f,blue=0.84f-(i%4)*0.17f;
                    box(x,0.65f,z,0.86f,0.37f,1.7f,red,0.48f,blue);
                    box(x,1.12f,z-0.18f,0.69f,0.32f,0.95f,0.28f,0.55f,0.76f);
                    for(int k=-1;k<=1;k+=2)for(int j=-1;j<=1;j+=2)
                        round(x+k*0.78f,0.33f,z+j*1.13f,0.22f,0.34f,0.34f,0.12f,0.13f,0.15f);
                    box(x,0.72f,z+1.71f,0.68f,0.10f,0.025f,1f,0.18f,0.12f);
                }
                // Animated transparent rain/dust: additional fill-rate and blending workload.
                GLES20.glEnable(GLES20.GL_BLEND);GLES20.glDepthMask(false);GLES20.glUniform1f(alpha,0.28f);
                for(int i=0;i<160;i++){
                    float x=(i*37%113-56)*0.23f+(float)Math.sin(t+i)*0.12f;
                    float y=7.35f-((i*19%71)*0.1f+t*(3f+i%3))%7.1f;
                    float z=3f-((i*23%193)*0.22f+t*4f)%42.5f;
                    box(x,y,z,0.025f,0.24f,0.025f,0.62f,0.77f,0.92f);
                }
                GLES20.glUniform1f(alpha,0.15f);
                for(int i=0;i<16;i++)round((i%4-1.5f)*2.5f,0.6f+(float)Math.sin(t+i)*0.2f,-4f-((i*3.7f+t*3f)%52f),1.6f,0.55f,1.2f,0.53f,0.58f,0.64f);
                GLES20.glDepthMask(true);GLES20.glDisable(GLES20.GL_BLEND);GLES20.glUniform1f(alpha,1f);
                SourceGameClock.drawCalls=drawCalls;SourceGameClock.triangles=triangles;
                SourceGameClock.frame(System.nanoTime());
            }catch(RuntimeException e){ready=false;SourceGameClock.failure=e.toString();}
        }
        private void box(float x,float y,float z,float sx,float sy,float sz,float r,float g,float b){
            draw(0,CUBE_VERTICES,x,y,z,sx,sy,sz,r,g,b);
        }
        private void round(float x,float y,float z,float sx,float sy,float sz,float r,float g,float b){
            draw(CUBE_VERTICES,ROUND_VERTICES,x,y,z,sx,sy,sz,r,g,b);
        }
        private void draw(int first,int count,float x,float y,float z,float sx,float sy,float sz,float r,float g,float b){
            GLES20.glUniform3f(center,x,y,z);GLES20.glUniform3f(scale,sx,sy,sz);GLES20.glUniform3f(color,r,g,b);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES,first,count);drawCalls++;triangles+=count/3;
        }
        private static FloatBuffer mesh(){
            float[][] p={{-1,-1,-1},{1,-1,-1},{1,1,-1},{-1,1,-1},{-1,-1,1},{1,-1,1},{1,1,1},{-1,1,1}};
            int[][] faces={{0,1,2,3},{4,5,6,7},{0,4,7,3},{1,5,6,2},{0,1,5,4},{3,2,6,7}};
            float[][] n={{0,0,-1},{0,0,1},{-1,0,0},{1,0,0},{0,-1,0},{0,1,0}};
            int[] triangles={0,1,2,0,2,3};float[][] tex={{0,0},{1,0},{1,1},{0,1}};
            FloatBuffer out=ByteBuffer.allocateDirect((CUBE_VERTICES+ROUND_VERTICES)*8*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            for(int f=0;f<6;f++)for(int corner:triangles)out.put(p[faces[f][corner]]).put(n[f]).put(tex[corner]);
            for(int lat=0;lat<ROUND_LAT;lat++)for(int lon=0;lon<ROUND_LON;lon++){
                sphereVertex(out,lat,lon);sphereVertex(out,lat+1,lon);sphereVertex(out,lat+1,lon+1);
                sphereVertex(out,lat,lon);sphereVertex(out,lat+1,lon+1);sphereVertex(out,lat,lon+1);
            }
            out.flip();return out;
        }
        private static void sphereVertex(FloatBuffer out,int lat,int lon){
            double a=Math.PI*lat/ROUND_LAT,b=2*Math.PI*lon/ROUND_LON;
            float x=(float)(Math.sin(a)*Math.cos(b)),y=(float)Math.cos(a),z=(float)(Math.sin(a)*Math.sin(b));
            out.put(x).put(y).put(z).put(x).put(y).put(z).put(lon/(float)ROUND_LON).put(lat/(float)ROUND_LAT);
        }
    }
}
