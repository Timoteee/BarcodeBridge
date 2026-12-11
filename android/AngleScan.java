package app.barcodebridge.local;

import java.util.*;
import com.google.zxing.*;
import com.google.zxing.common.BitArray;
import com.google.zxing.oned.MultiFormatOneDReader;

/** Samples straight lines across barcodes without rotating or blurring the image. */
final class AngleScan {
    private static final Map<DecodeHintType,Object> HINTS = new EnumMap<>(DecodeHintType.class);
    static {
        HINTS.put(DecodeHintType.TRY_HARDER,Boolean.TRUE);
        HINTS.put(DecodeHintType.POSSIBLE_FORMATS,Arrays.asList(
            BarcodeFormat.UPC_A,BarcodeFormat.UPC_E,BarcodeFormat.EAN_13,BarcodeFormat.EAN_8,
            BarcodeFormat.CODE_128,BarcodeFormat.CODE_39,BarcodeFormat.CODE_93));
    }
    static Result scan(byte[] y,int w,int h,boolean single,Collection<String> already, Collection<Result> output){
        if(y.length<w*h)return null;
        MultiFormatOneDReader reader=new MultiFormatOneDReader(HINTS);
        Set<String> known=new HashSet<>(already);
        HashMap<String,Integer> sightings=new HashMap<>();
        int radius=(int)Math.ceil(Math.hypot(w,h)/2);
        byte[] line=new byte[2*radius+1];
        int[] angles={0,90,10,170,80,100,20,160,70,110,30,150,60,120,40,140,50,130,45,135};
        for(int angle:angles){
            if(Thread.currentThread().isInterrupted())return null;
            double a=Math.toRadians(angle),dx=Math.cos(a),dy=Math.sin(a);
            double across=(Math.abs(dy)*w+Math.abs(dx)*h)/2.0;
            int step=Math.max(4,Math.min(w,h)/(single?48:80));
            for(int edge=0;edge<=across;edge+=step)for(int sign=1;sign>=(edge==0?1:-1);sign-=2){
                double cx=(w-1)/2.0-edge*sign*dy,cy=(h-1)/2.0+edge*sign*dx;
                int len=0, first=0;
                for(int n=-radius;n<=radius;n++){
                    int x=(int)Math.round(cx+n*dx),r=(int)Math.round(cy+n*dy);
                    if(x>=0&&x<w&&r>=0&&r<h){if(len==0)first=n;line[len++]=y[r*w+x];}
                }
                if(len<64)continue;
                for(int part=0;part<(single?1:3);part++){
                    int start=part==2?len/3:0,end=part==1?2*len/3:len;
                    BitArray bits=threshold(line,start,end);
                    for(int dir=0;dir<2;dir++){
                        try{
                            Result result=reader.decodeRow(edge,bits,HINTS);
                            String key=result.getBarcodeFormat()+"\u0000"+result.getText();
                            if(!known.contains(key)&&sightings.merge(key,1,Integer::sum)>=2){
                                ResultPoint[] raw=result.getResultPoints();
                                ArrayList<ResultPoint> translated=new ArrayList<>();
                                if(raw!=null)for(ResultPoint p:raw)if(p!=null){
                                    double n=first+(dir==0?start+p.getX():end-1-p.getX());
                                    translated.add(new ResultPoint((float)(cx+n*dx),(float)(cy+n*dy)));
                                }
                                result=new Result(result.getText(),result.getRawBytes(),translated.toArray(new ResultPoint[0]),result.getBarcodeFormat());
                                if(single)return result;
                                known.add(key);output.add(result);
                                if(known.size()>=BatchScan.LIMIT)return null;
                            }
                        }catch(ReaderException ignored){}finally{reader.reset();}
                        if(dir==0)bits.reverse();
                    }
                }
            }
        }
        return null;
    }
    private static BitArray threshold(byte[] line,int start,int end){
        int length=end-start;
        BitArray bits=new BitArray(length);
        // Local contrast avoids washed-out regions and mixed backgrounds.
        for(int tile=0;tile<length;tile+=12){
            int lo=255,hi=0;
            int from=Math.max(0,tile-20),to=Math.min(length,tile+32);
            for(int i=from;i<to;i++){int v=line[start+i]&255;if(v<lo)lo=v;if(v>hi)hi=v;}
            if(hi-lo<35)continue;
            int cut=lo+(hi-lo)*5/10;
            for(int i=tile;i<Math.min(tile+12,length);i++)if((line[start+i]&255)<cut)bits.set(i);
        }
        return bits;
    }
}
