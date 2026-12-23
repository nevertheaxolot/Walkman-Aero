precision lowp float;
attribute vec2 linedata;
uniform vec4 offset;
uniform float aspect_ratio;
uniform highp vec2 lrsum;
varying vec3 v_EyeDir;
varying vec3 v_Normal;
varying vec3 v_RNormal;
varying float v_Pos;
varying float v_PosY;
varying float v_Alpha;
uniform float brightness;
uniform mediump float scale;
uniform vec4 offscale;

void ro(inout vec2 a, in vec2 qw){
    a = vec2(dot(vec2(a.x,-a.y), qw.yx), dot(a, qw));
}
void glp(in vec2 ld, out vec4 pos, out vec3 normal){
    float ldx = ld.x;
    ldx = ldx-0.5;

    pos = vec4(ldx*4.0,
        cos(ld.y*3.14159),
        sin(ld.y*3.14159*sign(scale)),1.0);
    normal = normalize(vec3(ldx,pos.y,-pos.z));
    pos.yz *= 0.25*1.5*min(1.0,aspect_ratio);
}
void tr(inout vec3 a, in vec3 b){
    a += b;
}
void main() {

    vec2 ld = linedata;
    vec4 p;
    vec3 normal;
    glp(ld,p,normal);
    ld.x *= 0.5;

    float lr = (lrsum.x +lrsum.y)*10.0*brightness;

    vec4 sbase = (lrsum.x+vec2(lrsum.y,-lrsum.y).yxxx)*1.5*brightness+offset*100.0;
    
    float mar = min(1.0, aspect_ratio);

    float ldar = ld.x*2.0*aspect_ratio;
    float rx0 = lr*5.0+ld.x*8.6*mar;
    float rz0 = mix(
                sin(sbase.x*10.4+ldar),
                cos(-sbase.y*11.662-ldar),
                sin(sbase.z+ldar)*0.5+0.5);


    rx0*=1.5;
    rz0 *= 0.4*mar;

    vec4 rxz0qw = vec4(sin(vec2(rx0,rz0)), cos(vec2(rx0,rz0))).xzyw;

    gl_Position = p;

    gl_Position.y += rxz0qw.x*0.2;
    normal.xy += rxz0qw.x*0.2;
    normal = normalize(normal);
    
    ro(gl_Position.xy, rxz0qw.zw);
    gl_Position.y *= 1.25;
    
    gl_Position.x += sin(sbase.x*5.5)*0.34;

    gl_Position.xy *= 1.25 * brightness;
    
    gl_Position.z = 0.5;
    gl_Position.w = 1.0;

    v_Normal = normal;
    v_RNormal = normal;
    ro(v_RNormal.xy, rxz0qw.zw);
    ro(v_Normal.yz, rxz0qw.xy);

    v_EyeDir = normalize(vec3(gl_Position.xy*aspect_ratio,-2.0));

    float m = linedata.x*2.0-1.0;
    v_Pos = m*-m+1.0;
    v_PosY = abs(linedata.y-0.5)*-2.0+1.0;

    //VERY rough alpha estimate which breaks zero correctly.
    v_Alpha = abs(v_Normal.z*-1.5+1.5)*-1.0 + 1.0;
    if(v_Alpha < -0.4) gl_Position.z = 100.0;
}
