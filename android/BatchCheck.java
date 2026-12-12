package app.barcodebridge.local;

import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import java.util.*;

public class BatchCheck {
    static void paint(byte[] frame,int width,BarcodeFormat format,String text,int x,int y,int w,int h)throws Exception{
        BitMatrix m=new MultiFormatWriter().encode(text,format,w,h);
        for(int r=0;r<h;r++)for(int c=0;c<w;c++)frame[(y+r)*width+x+c]=(byte)(m.get(c,r)?0:255);
    }
    static void verify(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception{
        int width=1200,height=800;
        byte[] frame=new byte[width*height];Arrays.fill(frame,(byte)255);
        paint(frame,width,BarcodeFormat.CODE_128,"000123",30,50,500,130);
        paint(frame,width,BarcodeFormat.EAN_13,"4006381333931",630,500,530,130);
        paint(frame,width,BarcodeFormat.QR_CODE,"ignore-this",700,25,200,200);
        List<BatchScan.Code> codes=BatchScan.read(frame,width,height);
        verify(codes.size()==3,"Found "+codes.size()+" codes, expected 3");
        for(BatchScan.Code code:codes){
            verify(code.located(),"Missing highlight for "+code.format);
            for(ResultPoint point:code.points)verify(point.getX()>=0&&point.getX()<width&&point.getY()>=0&&point.getY()<height,"Highlight outside camera frame");
            float x=code.points[0].getX(),y=code.points[0].getY();
            if(code.value.equals("000123"))verify(x<540&&y<185,"First highlight does not cover the first printed barcode");
            if(code.value.equals("4006381333931"))verify(x>600&&y>485,"Second highlight does not cover the second printed barcode");
        }
        Map<String,BatchPlan.Entry<String>> entries=new HashMap<>();
        BatchPlan<String> plan=new BatchPlan<>(codes);
        for(BatchPlan.Entry<String> e:plan.entries)entries.put(e.code.value,e);
        BatchPlan.Entry<String> one=entries.get("000123"),two=entries.get("4006381333931"),ignored=entries.get("ignore-this");
        verify(one!=null&&two!=null&&ignored!=null,"Expected all exact payloads, including leading zeros");
        verify(plan.pending()==0&&plan.next()==null,"No default writes");
        verify(plan.assign(one,"Inventory!C42",String::equalsIgnoreCase),"Assign first");
        verify(!plan.assign(two,"inventory!c42",String::equalsIgnoreCase),"Reject duplicate cell");
        verify(plan.assign(two,"Parts!B2",String::equalsIgnoreCase),"Assign a different sheet");
        verify(plan.assign(ignored,"Parts!D2",String::equalsIgnoreCase),"Assign optional code");
        plan.clear(ignored);
        verify(plan.pending()==2,"Two writes ready, one unselected");
        one.check=true;
        verify(plan.hasChecks()&&plan.next()==two,"A write with no response is not automatically replayed");
        one.check=false;plan.block(one);
        verify(plan.hasBlocked()&&plan.next()==two,"Changed cell needs reassignment before retry");
        verify(plan.assign(one,"Inventory!C42",String::equalsIgnoreCase)&&!plan.hasBlocked(),"Explicit reassignment clears the block");
        Set<BatchPlan.Entry<String>> saved=new HashSet<>();
        while (plan.next()!=null) {BatchPlan.Entry<String> e=plan.next();saved.add(e);e.saved=true;}
        verify(saved.equals(new HashSet<>(Arrays.asList(one,two))),"Only assigned codes saved");
        for(int degrees:new int[]{0,90,180,270,17,-31,44,137,222,319}){
            int side=760;byte[] angled=new byte[side*side];Arrays.fill(angled,(byte)255);
            BitMatrix m=new MultiFormatWriter().encode("DEMO-123456",BarcodeFormat.CODE_128,470,88);
            double a=Math.toRadians(degrees),cos=Math.cos(a),sin=Math.sin(a);
            for(int r=0;r<side;r++)for(int c=0;c<side;c++){
                double x=c-side/2.0,y=r-side/2.0;
                int sx=(int)Math.round(cos*x+sin*y+m.getWidth()/2.0),sy=(int)Math.round(-sin*x+cos*y+m.getHeight()/2.0);
                if(sx>=0&&sx<m.getWidth()&&sy>=0&&sy<m.getHeight()&&m.get(sx,sy))angled[r*side+c]=0;
            }
            Result result=AngleScan.scan(angled,side,side,true,Collections.emptySet(),Collections.emptyList());
            verify(result!=null&&result.getText().equals("DEMO-123456"),"Read synthetic label rotated "+degrees+" degrees");
        }
        System.out.println("Rotated linear labels passed at 10 angles.");
        System.out.println("Mixed UPC-family, Code 128 and QR capture: passed; assignment, duplicate prevention, clearing and skipping unselected codes: passed.");
    }
}
