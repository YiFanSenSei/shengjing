// Lightweight reference inference for the offline comparison page. No network, storage or microphone.
const predictChime = (() => {
  const weights = __CNN_PARAMETERS__;
  const fft = 1024, bins = 64;
  const taper = Float64Array.from({length:800},(_,i)=>.5-.5*Math.cos(i*2*Math.PI/799));
  const reverse = Int32Array.from({length:800},(_,i)=>{
    let value=0;
    for(let j=0;j<10;j++){value=(value<<1)|(i&1); i>>=1;}
    return value;
  });
  const cos=Float64Array.from({length:512},(_,i)=>Math.cos(-i*Math.PI/512));
  const sin=Float64Array.from({length:512},(_,i)=>Math.sin(-i*Math.PI/512));
  const edges=Array.from({length:66},(_,i)=>800*Math.pow(8300/800,i/65)-700);
  const mel=[];
  for(let i=0;i<=512;i++){
    const f=i*16000/fft;
    for(let b=0;b<bins;b++){
      const w=Math.min((f-edges[b])/(edges[b+1]-edges[b]),(edges[b+2]-f)/(edges[b+2]-edges[b+1]));
      if(w>0)mel.push([i,b,w]);
    }
  }
  function spectrogram(pcm, steps) {
    const size=(steps-1)*5+40;
    const data=new Float32Array(size*bins).fill(Math.log(1e-10));
    const re=new Float64Array(fft), im=new Float64Array(fft), power=new Float64Array(bins);
    for(let t=21;t<size;t++){
      re.fill(0); im.fill(0); power.fill(0);
      for(let i=0;i<800;i++)re[reverse[i]]=taper[i]*pcm[(t-20)*800+i];
      for(let width=2;width<=fft;width*=2){
        const half=width/2, step=fft/width;
        for(let s=0;s<fft;s+=width){
          for(let a=s,j=0;a<s+half;a++,j+=step){
            const b=a+half, x=cos[j]*re[b]-sin[j]*im[b],y=sin[j]*re[b]+cos[j]*im[b];
            re[b]=re[a]-x; im[b]=im[a]-y; re[a]+=x; im[a]+=y;
          }
        }
      }
      for(const [i,b,w] of mel)power[b]+=(re[i]*re[i]+im[i]*im[i])*w;
      for(let b=0;b<bins;b++)data[t*bins+b]=Math.log(Math.max(1e-10,power[b]));
    }
    return data;
  }
  function score(data,offset) {
    let h=40,w=64,c=1,x=new Float32Array(h*w);
    let peak=-8;
    for(let i=0;i<x.length;i++)peak=Math.max(peak,data[offset+i]);
    for(let i=0;i<x.length;i++)x[i]=Math.max(-1,1+(data[offset+i]-peak)/Math.log(1000));
    for(const [size,width,filter,bias] of weights.blocks){
      const rh=Math.ceil(h/2),rw=Math.ceil(w/2);
      const dy=Math.floor(((rh-1)*2+size-h)/2),dx=Math.floor(((rw-1)*2+size-w)/2);
      const out=new Float32Array(rh*rw*width);
      for(let i=0;i<rh;i++)for(let j=0;j<rw;j++){
        const start=(i*rw+j)*width;
        out.set(bias,start);
        for(let a=0;a<size;a++){
          const r=i*2+a-dy;
          if(r<0||r>=h)continue;
          for(let b=0;b<size;b++){
            const s=j*2+b-dx;
            if(s<0||s>=w)continue;
            const from=(r*w+s)*c;
            for(let ch=0;ch<c;ch++){
              const v=x[from+ch];
              if(v===0)continue;
              const k=((a*size+b)*c+ch)*width;
              for(let o=0;o<width;o++)out[start+o]+=v*filter[k+o];
            }
          }
        }
        for(let o=0;o<width;o++)if(out[start+o]<0)out[start+o]=0;
      }
      h=rh; w=rw; c=width; x=out;
    }
    const result=weights.bias.slice();
    for(let ch=0;ch<c;ch++){
      let total=0,max=0;
      for(let i=ch;i<x.length;i+=c){total+=x[i];max=Math.max(max,x[i]);}
      for(let k=0;k<2;k++)result[k]+=total/(w*h)*weights.head[ch*2+k]+max*weights.head[(ch+c)*2+k];
    }
    return result;
  }
  return async function(pcm16,progress=()=>{}){
    const steps=Math.floor(pcm16.length/4000)-3;
    if(steps<1||steps>305)throw new Error('请使用不超过 75 秒的声音。');
    const data=spectrogram(pcm16,steps), output=[];
    for(let i=0;i<steps;i++){
      output.push(score(data,i*5*bins));
      if(i%8===7){progress((i+1)/steps); await new Promise(r=>setTimeout(r,0));}
    }
    progress(1);
    return output;
  };
})();
