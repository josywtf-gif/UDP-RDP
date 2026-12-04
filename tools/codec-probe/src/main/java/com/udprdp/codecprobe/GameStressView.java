package com.udprdp.codecprobe;

import android.content.Context;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.SystemClock;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Real-time 3D city drive; identical time-based scene in every diagnostic slot. */
final class GameStressView extends GLSurfaceView {
    GameStressView(Context context){
        super(context);
        setEGLContextClientVersion(2);
        setEGLConfigChooser(8,8,8,8,16,0);
        setRenderer(new City());
        setRenderMode(RENDERMODE_CONTINUOUSLY);
    }
    private static final class City implements Renderer {
        private static final String VERTEX=
            "attribute vec3 aPos; attribute vec3 aNormal; attribute vec2 aUv;"+
            "uniform mat4 uVp; uniform vec3 uCenter,uScale;"+
            "varying mediump vec3 vWorld,vNormal; varying mediump vec2 vUv;"+
            "void main(){vWorld=aPos*uScale+uCenter;vNormal=aNormal;vUv=aUv;gl_Position=uVp*vec4(vWorld,1.0);}";
        private static final String FRAGMENT=
            "precision mediump float; varying mediump vec3 vWorld,vNormal; varying mediump vec2 vUv;"+
            "uniform vec3 uColor,uEye; uniform float uTime; uniform sampler2D uTex;"+
            "void main(){vec3 n=normalize(vNormal);vec3 eye=normalize(uEye-vWorld);"+
            "vec2 uv=vUv*vec2(3.0,4.0);vec3 tex=texture2D(uTex,uv).rgb;"+
            "vec3 detail=texture2D(uTex,uv*2.7).rgb;"+
            "vec3 albedo=uColor*(0.35+0.65*tex)*(0.65+0.35*detail);"+
            "vec3 sun=normalize(vec3(-0.45,0.8,0.3));float lit=0.28+0.85*max(dot(n,sun),0.0);"+
            "vec3 light=vec3(6.0*sin(uTime*0.8),3.0,-12.0+8.0*cos(uTime*0.6))-vWorld;"+
            "float d=max(length(light),0.1);vec3 l=light/d;"+
            "float spec=pow(max(dot(n,normalize(l+eye)),0.0),24.0);"+
            "vec3 c=albedo*lit+(albedo*max(dot(n,l),0.0)+vec3(spec))*vec3(1.0,0.72,0.35)*15.0/(1.0+d*d);"+
            "float fog=clamp(length(vWorld-uEye)/155.0,0.0,0.85);"+
            "gl_FragColor=vec4(mix(c,vec3(0.13,0.20,0.29),fog),1.0);}";
        private final FloatBuffer vertices=mesh();
        private final float[] projection=new float[16],view=new float[16],vp=new float[16];
        private int program,pos,normal,uv,center,scale,color,eye,time,matrix;
        private boolean ready;
        @Override public void onSurfaceCreated(GL10 unused,EGLConfig config){
            try{
                int v=shader(GLES20.GL_VERTEX_SHADER,VERTEX),f=shader(GLES20.GL_FRAGMENT_SHADER,FRAGMENT);
                program=GLES20.glCreateProgram();GLES20.glAttachShader(program,v);GLES20.glAttachShader(program,f);
                GLES20.glLinkProgram(program);int[] ok=new int[1];
                GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,ok,0);
                if(ok[0]==0)throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
                GLES20.glDeleteShader(v);GLES20.glDeleteShader(f);
                GLES20.glUseProgram(program);
                pos=GLES20.glGetAttribLocation(program,"aPos");normal=GLES20.glGetAttribLocation(program,"aNormal");uv=GLES20.glGetAttribLocation(program,"aUv");
                center=uniform("uCenter");scale=uniform("uScale");color=uniform("uColor");eye=uniform("uEye");time=uniform("uTime");matrix=uniform("uVp");
                vertices.position(0);GLES20.glVertexAttribPointer(pos,3,GLES20.GL_FLOAT,false,32,vertices);
                vertices.position(3);GLES20.glVertexAttribPointer(normal,3,GLES20.GL_FLOAT,false,32,vertices);
                vertices.position(6);GLES20.glVertexAttribPointer(uv,2,GLES20.GL_FLOAT,false,32,vertices);
                GLES20.glEnableVertexAttribArray(pos);GLES20.glEnableVertexAttribArray(normal);GLES20.glEnableVertexAttribArray(uv);
                int[] texture=new int[1];GLES20.glGenTextures(1,texture,0);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture[0]);
                ByteBuffer pixels=ByteBuffer.allocateDirect(256*256*4);int seed=17;
                for(int y=0;y<256;y++)for(int x=0;x<256;x++){
                    seed=seed*1664525+1013904223;int noise=(seed>>>26)&63;
                    boolean window=x%32>4&&x%32<27&&y%32>5&&y%32<25;
                    int c=(window?135:68)+noise;
                    pixels.put((byte)c).put((byte)(c*9/10)).put((byte)Math.min(255,c+18)).put((byte)255);
                }
                pixels.flip();
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_RGBA,256,256,0,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,pixels);
                GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR_MIPMAP_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);
                GLES20.glUniform1i(uniform("uTex"),0);
                GLES20.glEnable(GLES20.GL_DEPTH_TEST);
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
            GLES20.glViewport(0,0,w,h);SourceGameClock.viewport=w+"x"+h;
            Matrix.perspectiveM(projection,0,66f,w/(float)Math.max(1,h),0.15f,180f);
        }
        @Override public void onDrawFrame(GL10 unused){
            if(!ready)return;
            try{
                float t=SourceGameClock.phaseMs(SystemClock.elapsedRealtime())/1000f;
                float ex=2.0f*(float)Math.sin(t*0.53),ey=2.7f+0.25f*(float)Math.sin(t*1.7);
                Matrix.setLookAtM(view,0,ex,ey,4,ex+3f*(float)Math.sin(t*0.9),1.8f,-19,0,1,0);
                Matrix.multiplyMM(vp,0,projection,0,view,0);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT|GLES20.GL_DEPTH_BUFFER_BIT);
                GLES20.glUniformMatrix4fv(matrix,1,false,vp,0);GLES20.glUniform3f(eye,ex,ey,4);GLES20.glUniform1f(time,t);
                float travel=t*13f;
                box(0,-0.3f,-75,45,0.3f,95,0.24f,0.27f,0.31f);
                for(int i=0;i<20;i++){
                    float z=12f-((i*9f+travel)%180f);
                    box(0,0.015f,z,0.095f,0.015f,1.7f,0.93f,0.78f,0.30f);
                    for(int side=-1;side<=1;side+=2){
                        float x=side*12f,h=3.5f+((i*17+(side+1)*7)%11)*0.85f;
                        box(x,h,z,4.1f,h,3.8f,0.42f+i%3*0.15f,0.57f,0.68f);
                        box(x,h*2+0.45f,z,3.4f,0.45f,3.1f,0.58f,0.62f,0.71f);
                        box(side*22f,h+3,z,4.8f,h+3,4f,0.48f,0.52f,0.64f);
                        box(side*6.8f,1.9f,z,0.12f,1.9f,0.12f,0.42f,0.44f,0.48f);
                        box(side*6.8f,3.9f,z,0.42f,0.13f,0.3f,1f,0.81f,0.4f);
                        box(side*8f,0.19f,z,1.1f,0.19f,4.5f,0.48f,0.49f,0.51f);
                    }
                }
                // Independent moving vehicles: update transforms, multiple meshes per vehicle.
                for(int i=0;i<28;i++){
                    float z=10f-((i*5.9f+t*(4f+(i%5)*2f))%165f);
                    float x=(i%2==0?-1:1)*(2.2f+(i%3)*1.3f)+0.4f*(float)Math.sin(t*1.4+i);
                    float red=0.25f+(i%4)*0.19f,blue=0.84f-(i%4)*0.17f;
                    box(x,0.65f,z,0.86f,0.37f,1.7f,red,0.48f,blue);
                    box(x,1.12f,z-0.18f,0.69f,0.32f,0.95f,0.28f,0.55f,0.76f);
                    for(int k=-1;k<=1;k+=2)for(int j=-1;j<=1;j+=2)
                        box(x+k*0.78f,0.33f,z+j*1.13f,0.22f,0.31f,0.34f,0.12f,0.13f,0.15f);
                    box(x,0.72f,z+1.71f,0.68f,0.10f,0.025f,1f,0.18f,0.12f);
                }
                SourceGameClock.frame(System.nanoTime());
            }catch(RuntimeException e){ready=false;SourceGameClock.failure=e.toString();}
        }
        private void box(float x,float y,float z,float sx,float sy,float sz,float r,float g,float b){
            GLES20.glUniform3f(center,x,y,z);GLES20.glUniform3f(scale,sx,sy,sz);GLES20.glUniform3f(color,r,g,b);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,36);
        }
        private static FloatBuffer mesh(){
            float[][] p={{-1,-1,-1},{1,-1,-1},{1,1,-1},{-1,1,-1},{-1,-1,1},{1,-1,1},{1,1,1},{-1,1,1}};
            int[][] faces={{0,1,2,3},{4,5,6,7},{0,4,7,3},{1,5,6,2},{0,1,5,4},{3,2,6,7}};
            float[][] n={{0,0,-1},{0,0,1},{-1,0,0},{1,0,0},{0,-1,0},{0,1,0}};
            int[] triangles={0,1,2,0,2,3};float[][] tex={{0,0},{1,0},{1,1},{0,1}};
            FloatBuffer out=ByteBuffer.allocateDirect(36*8*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            for(int f=0;f<6;f++)for(int corner:triangles)out.put(p[faces[f][corner]]).put(n[f]).put(tex[corner]);
            out.flip();return out;
        }
    }
}
