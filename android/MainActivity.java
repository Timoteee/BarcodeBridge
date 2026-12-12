package app.barcodebridge.local;

import android.Manifest;
import android.app.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.hardware.Camera;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.net.*;
import java.io.*;
import java.security.MessageDigest;
import java.security.cert.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.json.*;
import com.google.zxing.*;

public class MainActivity extends Activity {
    private final ExecutorService network=Executors.newSingleThreadExecutor();
    private final ExecutorService decoder=Executors.newSingleThreadExecutor();
    private final MultiFormatReader reader=new MultiFormatReader();
    private LinearLayout root;
    private TextView status;
    private URL endpoint;
    private String secret, book="", sheet="";
    private SSLSocketFactory socketFactory;
    private JSONArray sheets, rows;
    private int row=1,col=1,maxRow=1048576,maxCol=16384;
    private Target selected;
    private HorizontalScrollView currentWide;
    private ScrollView currentTall;
    private int offsetX,offsetY;
    private Camera camera;
    private boolean scanning,busy;
    private volatile int scanId;
    private boolean pairing,batchCamera;
    private BatchPlan<Target> batch;
    private BatchPlan.Entry<Target> assigning;
    private String batchNotice="";
    private boolean captureInProgress;
    private boolean batchSaving;
    private boolean pickingCode;
    private int previewRotation;
    private String notice="", receipt="", workbookKey="";
    private boolean advance;
    private Target recoveryTarget;
    private String recoveryText="",recoveryBook="";
    private TextView cameraStatus;
    private int pickerChoice=-1;
    private Button pickerAccept;
    private SnapshotView activePicture;
    private int batchY;
    private Target deviceAnchor;
    private android.graphics.Bitmap deviceSnapshot;
    private int deviceRotation;

    private static final int NAV=0xff173c33, INK=0xff12241f, LIGHT=0xfff0f5f2, PALE=0xffd8eade;

    static class Target {
        String sheet,token,text; int row,col; boolean occupied;
        Target(String sheet, int row,int col,JSONObject cell) {
            this.sheet=sheet;this.row=row;this.col=col;
            token=cell.optString("token");text=cell.optString("text");occupied=cell.optBoolean("occupied");
        }
        String label(){return sheet+"!"+letters(col)+row;}
    }

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        if (Build.VERSION.SDK_INT>=23) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        reader.setHints(Collections.singletonMap(DecodeHintType.TRY_HARDER,Boolean.TRUE));
        advance=getPreferences(MODE_PRIVATE).getBoolean("advance",false);
        restoreWork();
        render();
    }
    @Override protected void onPause() {super.onPause(); if(scanning){ stopCamera(); scanning=false;render(); }}
    @Override protected void onDestroy() {stopCamera();network.shutdownNow();decoder.shutdownNow();super.onDestroy();}
    @Override public void onBackPressed(){if(pickingCode){pickingCode=false;activePicture=null;render();}else if(scanning){stopCamera();scanning=false;render();}else if(assigning!=null&&!busy){assigning=null;render();}else if(batch!=null&&!busy){finishBatch();}else if(!busy)super.onBackPressed();}
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] results) {
        super.onRequestPermissionsResult(code,p,results);
        if(code==1&&results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED) openScanner(pairing,batchCamera);
        else toast("Allow camera access to scan. You can still enter a barcode manually.");
    }

    private int dp(int i){return Math.round(i*getResources().getDisplayMetrics().density);}
    private TextView label(String text,int size){
        TextView t=new TextView(this);t.setText(text);t.setTextSize(size);t.setTextColor(INK);t.setPadding(dp(8),dp(5),dp(8),dp(5));return t;
    }
    private Button button(String text,Runnable tap) {
        Button b=new Button(this);b.setText(text);b.setAllCaps(false);b.setTextColor(INK);
        b.setBackgroundTintList(ColorStateList.valueOf(PALE));b.setOnClickListener(v->tap.run());return b;
    }
    private void flex(LinearLayout l,View v){l.addView(v,new LinearLayout.LayoutParams(0,-2,1));}
    private LinearLayout line(){return new LinearLayout(this);}
    private void base(){
        root=new LinearLayout(this);root.setOrientation(1);root.setBackgroundColor(LIGHT);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            v.setPadding(dp(12)+insets.getSystemWindowInsetLeft(),dp(6)+insets.getSystemWindowInsetTop(),dp(12)+insets.getSystemWindowInsetRight(),dp(8)+insets.getSystemWindowInsetBottom());return insets;
        });
        setContentView(root);root.requestApplyInsets();
        TextView h=label("Barcode Bridge",27);h.setTypeface(null,1);root.addView(h);
    }
    private void render(){
        if(isFinishing()||isDestroyed())return;
        base();
        if(endpoint!=null&&!workbookKey.isEmpty()&&batch!=null&&assigning==null&&draftMatches()){renderBatch();return;}
        if(endpoint==null){
            root.addView(label("Excel on your PC, scanner in your hand.",17));
            if(recoveryTarget!=null||batch!=null)root.addView(label("Unfinished work is kept on this phone. Pair with the same workbook to resume.",14));
            root.addView(label("Open BarcodeBridge.exe on Windows and choose your workbook. Connect both devices to the same trusted Wi-Fi or local network.",16));
            root.addView(button("Scan pairing QR",()->openScanner(true)));
            return;
        }
        root.addView(label(book.isEmpty()?"Connecting to Excel…":book,17));
        LinearLayout actions=line();
        if(assigning!=null)flex(actions,button("Back to codes",()->{if(!busy){assigning=null;render();}}));
        else flex(actions,button("Connection",()->connectionMenu()));
        flex(actions,button("Refresh",()->{if(!busy){if(sheets==null)loadSheets();else loadRows();}}));
        root.addView(actions);
        status=label(notice,14);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);root.addView(status);
        if(sheets==null||sheets.length()==0)return;
        if((batch!=null||recoveryTarget!=null)&&!draftMatches()){
            root.addView(label("Unfinished work belongs to another workbook. Re-pair with it to continue.",14));
            root.addView(button("Discard local draft",()->new AlertDialog.Builder(this)
                .setTitle("Discard the local draft?").setMessage("Changes already saved in Excel are not undone.")
                .setNegativeButton("Cancel",null).setPositiveButton("Discard",(a,b)->{batch=null;deviceAnchor=null;deviceSnapshot=null;recoveryTarget=null;persistWork();loadRows();}).show()));
            return;
        }
        if(recoveryTarget!=null){
            root.addView(label("Check Excel before retrying: "+recoveryTarget.label(),15));
            root.addView(button("Check saved value",()->verifySingle()));
            return;
        }
        LinearLayout controls=line();
        flex(controls,button(sheet+" ▾",()->chooseSheet()));
        flex(controls,button("Go to cell",()->jump()));
        root.addView(controls);
        LinearLayout nav=line();
        flex(nav,button("‹ Columns",()->navigate(row,Math.max(1,col-6))));
        flex(nav,button("Columns ›",()->navigate(row,Math.min(maxCol,col+6))));
        root.addView(nav);
        LinearLayout top=line();
        tile(top,"#",54,PALE,null);
        HorizontalScrollView headScroll=new HorizontalScrollView(this);
        headScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout heads=line();headScroll.addView(heads);
        top.addView(headScroll,new LinearLayout.LayoutParams(0,-2,1));root.addView(top);
        ScrollView tall=new ScrollView(this);currentTall=tall;
        LinearLayout body=line();
        LinearLayout gutter=new LinearLayout(this);gutter.setOrientation(1);
        body.addView(gutter);
        HorizontalScrollView wide=new HorizontalScrollView(this);
        currentWide=wide;
        LinearLayout grid=new LinearLayout(this);grid.setOrientation(1);wide.addView(grid);
        body.addView(wide,new LinearLayout.LayoutParams(0,-2,1));
        tall.addView(body);root.addView(tall,new LinearLayout.LayoutParams(-1,0,1));
        wide.setOnScrollChangeListener((v,x,y,oldX,oldY)->{headScroll.scrollTo(x,0);offsetX=x;});
        headScroll.setOnScrollChangeListener((v,x,y,oldX,oldY)->{if(wide.getScrollX()!=x)wide.scrollTo(x,0);});
        tall.setOnScrollChangeListener((v,x,y,oldX,oldY)->offsetY=y);
        if(rows!=null&&rows.length()>0){
            JSONArray first=rows.optJSONArray(0);
            for(int c=0;c<first.length();c++)tile(heads,letters(col+c),110,PALE,null);
            for(int r=0;r<rows.length();r++){
                LinearLayout one=line();JSONArray cells=rows.optJSONArray(r);
                tile(gutter,""+(row+r),54,PALE,null);
                for(int c=0;c<cells.length();c++){
                    Target t=new Target(sheet,row+r,col+c,cells.optJSONObject(c));
                    boolean chosen=selected!=null&&t.row==selected.row&&t.col==selected.col;
                    tile(one,t.text.isEmpty()?(t.occupied?"(formula)":"·"):t.text,110,chosen?0xffa8daba:Color.WHITE,()->select(t));
                    View cell=one.getChildAt(one.getChildCount()-1);
                    cell.setContentDescription(t.label()+", "+(t.text.isEmpty()?(t.occupied?"formula":"empty"):t.text)+(chosen?", selected":""));
                    cell.setSelected(chosen);
                }
                grid.addView(one);
            }
            final int x=offsetX,y=offsetY;
            wide.post(()->wide.scrollTo(x,0));tall.post(()->tall.scrollTo(0,y));
        }
        LinearLayout page=line();
        flex(page,button("‹ Rows",()->navigate(Math.max(1,row-12),col)));
        flex(page,button("Rows ›",()->navigate(Math.min(maxRow,row+12),col)));
        root.addView(page);
        if(assigning!=null){
            root.addView(label("Tap a cell for "+assigning.code.value,16));
            return;
        }
        if(!receipt.isEmpty())root.addView(label(receipt,13));
        Button batchButton=button("Batch / Device row",()->scanMenu());
        batchButton.setEnabled(!busy);
        root.addView(batchButton);
        TextView target=label(selected==null?"Tap a cell to choose where the barcode goes.":"Selected: "+selected.label(),16);root.addView(target);
        LinearLayout write=line();
        Button scan=button("Scan barcode",()->openScanner(false));
        Button type=button(selected!=null&&selected.occupied?"Edit text":"Enter text",()->manual());
        scan.setEnabled(selected!=null&&!busy);type.setEnabled(selected!=null&&!busy);
        if(scan.isEnabled()){scan.setBackgroundTintList(ColorStateList.valueOf(NAV));scan.setTextColor(Color.WHITE);}
        flex(write,scan);flex(write,type);root.addView(write);
        LinearLayout cellActions=line();
        Button more=button("Cell actions",()->cellMenu());
        more.setEnabled(selected!=null&&!busy);flex(cellActions,more);
        CheckBox advanceBox=new CheckBox(this);advanceBox.setText("Advance one row");advanceBox.setChecked(advance);
        advanceBox.setOnCheckedChangeListener((b,on)->{advance=on;getPreferences(MODE_PRIVATE).edit().putBoolean("advance",on).apply();});
        flex(cellActions,advanceBox);root.addView(cellActions);
    }
    private void cellMenu(){
        if(selected==null||busy)return;
        ArrayList<String> options=new ArrayList<>();options.add("Copy text");
        if(selected.row>1)options.add("Copy from above");
        if(selected.occupied)options.add("Clear cell");
        new AlertDialog.Builder(this).setTitle(selected.label()).setItems(options.toArray(new String[0]),(d,k)->{
            String action=options.get(k);
            if(action.equals("Clear cell"))clearCell();else readCellText(action.equals("Copy from above"));
        }).show();
    }
    private void connectionMenu(){
        if(busy)return;
        new AlertDialog.Builder(this).setTitle("Windows connection")
            .setItems(new String[]{"Pair or reconnect","Refresh worksheet list"},(d,k)->{if(k==0)openScanner(true);else loadSheets();}).show();
    }
    private void tile(LinearLayout l,String value,int width,int color,Runnable tap){
        TextView t=label(value,14);t.setBackgroundColor(color);t.setMaxLines(2);t.setEllipsize(android.text.TextUtils.TruncateAt.END);t.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(width),dp(48));p.setMargins(0,0,dp(1),dp(1));l.addView(t,p);
        if(tap!=null){t.setFocusable(true);t.setOnClickListener(v->tap.run());}
    }
    private void chooseSheet(){
        if(busy)return;
        String[] names=new String[sheets.length()];for(int i=0;i<names.length;i++)names[i]=sheets.optString(i);
        new AlertDialog.Builder(this).setTitle("Worksheet").setItems(names,(d,i)->{sheet=names[i];navigate(1,1);}).show();
    }
    private void jump(){
        if(busy)return;
        EditText input=new EditText(this);input.setSingleLine();input.setHint("For example: C42");
        new AlertDialog.Builder(this).setTitle("Go to cell").setView(input).setNegativeButton("Cancel",null)
          .setPositiveButton("Go",(d,w)->{
            String a=input.getText().toString().trim().toUpperCase(Locale.ROOT);
            if(!a.matches("[A-Z]{1,3}[1-9][0-9]{0,6}")){toast("Enter a cell like C42");return;}
            int i=0,c=0;while(Character.isLetter(a.charAt(i))){c=c*26+a.charAt(i)-'A'+1;i++;}
            int r=Integer.parseInt(a.substring(i));
            if(r>maxRow||c>maxCol){toast("Cell is outside this worksheet");return;}
            navigate(r,c);
          }).show();
    }
    private static String letters(int c){StringBuilder s=new StringBuilder();while(c>0){c--;s.insert(0,(char)('A'+c%26));c/=26;}return s.toString();}
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void select(Target t){if(!busy){offsetX=currentWide.getScrollX();offsetY=currentTall.getScrollY();
        if(assigning!=null){assignCell(t);return;}
        selected=t;render();}}
    private void navigate(int r,int c){if(busy)return;row=r;col=c;offsetX=offsetY=0;selected=null;rows=null;loadRows();}
    private JSONObject query(String action){JSONObject q=new JSONObject();try{q.put("action",action);}catch(Exception ignored){}return q;}
    private JSONObject cellQuery(String action,String tab,int r,int c){
        JSONObject q=query(action);try{q.put("sheet",tab).put("row",r).put("col",c);if(!workbookKey.isEmpty())q.put("workbookId",workbookKey);}catch(Exception ignored){}return q;
    }
    interface Answer {void done(JSONObject data);}
    private void request(JSONObject q, Answer answer){
        busy=true;
        network.execute(()->{
            JSONObject data;HttpsURLConnection connection=null;
            try{
                connection=(HttpsURLConnection)endpoint.openConnection(java.net.Proxy.NO_PROXY);
                connection.setSSLSocketFactory(socketFactory);
                connection.setHostnameVerifier((host,session)->endpoint.getHost().equals(host));
                connection.setConnectTimeout(5000);connection.setReadTimeout(12000);connection.setInstanceFollowRedirects(false);
                connection.setRequestMethod("POST");connection.setRequestProperty("Authorization","Bearer "+secret);
                connection.setRequestProperty("Content-Type","application/json; charset=utf-8");connection.setDoOutput(true);
                byte[] bytes=q.toString().getBytes("UTF-8");connection.setFixedLengthStreamingMode(bytes.length);
                try(OutputStream os=connection.getOutputStream()){os.write(bytes);}
                int code=connection.getResponseCode();
                try(InputStream in=code>=400?connection.getErrorStream():connection.getInputStream()){
                    if(in==null)throw new IOException("No reply");
                    ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[4096];int n;
                    while((n=in.read(buf))!=-1){out.write(buf,0,n);if(out.size()>128*1024)throw new IOException("Reply too large");}
                    data=new JSONObject(out.toString("UTF-8"));
                }
            }catch(Exception e){data=query("error");try{data.put("error","No confirmation from the PC. Check the receiver and Wi-Fi.");data.put("uncertain",true);}catch(Exception ignored){}}
            finally{if(connection!=null)connection.disconnect();}
            JSONObject result=data;runOnUiThread(()->{if(!isFinishing()&&!isDestroyed()){busy=false;answer.done(result);}});
        });
    }
    private void acceptPair(String text){
        try{
            URI u=new URI(text);
            if(!"https".equals(u.getScheme())||u.getUserInfo()!=null||u.getQuery()!=null||(!u.getPath().isEmpty()&&!"/".equals(u.getPath()))||u.getPort()!=48721)throw new Exception();
            String ip=u.getHost(),key=u.getFragment();
            if(ip==null||!ip.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")||!InetAddress.getByName(ip).isSiteLocalAddress()||key==null||!key.matches("[A-Za-z0-9_-]{32}\\.[A-Za-z0-9_-]{43}"))throw new Exception();
            byte[] pin=android.util.Base64.decode(key.substring(33),android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|android.util.Base64.NO_PADDING);
            X509TrustManager trust=new X509TrustManager(){
                public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
                public void checkClientTrusted(X509Certificate[] x,String a)throws CertificateException{throw new CertificateException();}
                public void checkServerTrusted(X509Certificate[] x,String a)throws CertificateException{
                    try{if(x==null||x.length==0||!MessageDigest.isEqual(pin,MessageDigest.getInstance("SHA-256").digest(x[0].getEncoded())))throw new CertificateException("Receiver does not match QR");
                        x[0].checkValidity();
                    }catch(java.security.GeneralSecurityException ex){throw new CertificateException(ex);}
                }
            };
            SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,new TrustManager[]{trust},null);
            socketFactory=tls.getSocketFactory();endpoint=new URL("https://"+ip+":48721/api");secret=key.substring(0,32);
            selected=null;rows=null;sheets=null;sheet="";book="";workbookKey="";row=col=1;offsetX=offsetY=0;notice="";loadSheets();
        }catch(Exception e){toast("Scan the pairing QR shown by BarcodeBridge.exe.");}
    }
    private void loadSheets(){
        notice="Connecting…";
        request(query("sheets"),res->{
            if(res.has("error")){notice=res.optString("error");render();return;}
            book=res.optString("book");workbookKey=res.optString("workbookId");
            receipt=workbookKey.equals(getPreferences(MODE_PRIVATE).getString("receiptBook",""))?getPreferences(MODE_PRIVATE).getString("receipt",""):"";
            sheets=res.optJSONArray("sheets");
            if(sheets==null||sheets.length()==0){notice="No visible worksheets.";render();return;}
            sheet=sheets.optString(0);
            if(batch!=null&&draftMatches()){assigning=null;render();return;}
            if(recoveryTarget!=null&&draftMatches()){
                sheet=recoveryTarget.sheet;row=recoveryTarget.row;col=recoveryTarget.col;
                notice="Unconfirmed save kept on this phone.";render();return;
            }
            loadRows();
        });render();
    }
    private void loadRows(){loadRows("");}
    private void loadRows(String prefix){loadRows(prefix,selected==null?0:selected.row,selected==null?0:selected.col,false);}
    private void loadRows(String prefix,int keepRow,int keepCol,boolean scanNext){
        selected=null;rows=null;notice=prefix.isEmpty()?"Loading worksheet…":prefix;
        request(cellQuery("preview",sheet,row,col),res->{
            notice=res.has("error")?(prefix+" "+res.optString("error")).trim():prefix;
            rows=res.optJSONArray("rows");maxRow=res.optInt("maxRow",maxRow);maxCol=res.optInt("maxCol",maxCol);
            selected=targetAt(keepRow,keepCol);
            if(scanNext&&selected!=null&&selected.occupied)notice="Paused: "+selected.label()+" is already filled.";
            if(scanNext&&selected!=null&&!selected.occupied&&hasWindowFocus()){render();openScanner(false);return;}
            render();
        });render();
    }
    private Target targetAt(int r,int c){
        if(rows==null||r<row||c<col)return null;
        JSONArray line=rows.optJSONArray(r-row);
        JSONObject obj=line==null?null:line.optJSONObject(c-col);
        return obj==null?null:new Target(sheet,r,c,obj);
    }
    private void clearCell(){
        Target t=selected;if(t==null||!t.occupied||busy)return;
        new AlertDialog.Builder(this).setTitle("Clear "+t.label()+"?")
            .setMessage("This removes the contents without shifting cells or changing formatting.")
            .setNegativeButton("Cancel",null).setPositiveButton("Clear",(d,w)->{
                if(workbookKey.isEmpty()){toast("Update the Windows receiver before clearing cells.");return;}
                JSONObject q=cellQuery("clear",t.sheet,t.row,t.col);
                try{q.put("token",t.token).put("replace",true).put("workbookId",workbookKey);}catch(JSONException ex){return;}
                notice="Clearing "+t.label()+"…";
                request(q,res->{
                    if(res.optBoolean("saved"))loadRows("Cleared "+t.label()+".");
                    else{
                        notice=res.optString("error","Excel did not confirm the clear.");
                        if(notice.equals("Invalid worksheet or cell."))notice="Update the Windows receiver to clear cells.";
                        if(res.optBoolean("conflict")||res.optBoolean("uncertain"))selected=null;
                        render();
                    }
                });render();
            }).show();
    }
    private void readCellText(boolean above){
        Target t=selected;
        if(busy||t==null||(above&&t.row<2))return;
        request(cellQuery("cellText",t.sheet,above?t.row-1:t.row,t.col),reply->{
            if(reply.has("error")){
                notice=reply.optString("error");
                if(notice.equals("Invalid worksheet or cell."))notice="Update the Windows receiver to use cell copying.";
                render();return;
            }
            render();
            String value=reply.optString("text");
            if(value.isEmpty()){toast(above?"The cell above is empty.":"This cell has no text.");return;}
            if(above){send(value,false);return;}
            android.content.ClipData clip=android.content.ClipData.newPlainText("Excel cell text",value);
            if(Build.VERSION.SDK_INT>=33){
                android.os.PersistableBundle flags=new android.os.PersistableBundle();
                flags.putBoolean("android.content.extra.IS_SENSITIVE",true);
                clip.getDescription().setExtras(flags);
            }
            ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(clip);
            if(Build.VERSION.SDK_INT<33)toast("Copied "+t.label());
        });render();
    }
    private void manual(){
        Target t=selected;
        if(busy||t==null)return;
        if(!t.occupied){showTextEditor(t,"",false);return;}
        notice="Loading "+t.label()+"…";
        request(cellQuery("cellText",t.sheet,t.row,t.col),reply->{
            if(reply.has("error")){
                notice=reply.optString("error");
                if(notice.equals("Invalid worksheet or cell."))notice="Update the Windows receiver to edit existing text.";
                render();return;
            }
            notice="";render();showTextEditor(t,reply.optString("text"),true);
        });render();
    }
    private void showTextEditor(Target t,String original,boolean editing){
        EditText input=new EditText(this);
        input.setSingleLine(false);input.setMaxLines(4);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint("Text or barcode number");input.setText(original);input.setSelection(input.length());
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle((editing?"Edit ":"Enter text for ")+t.label()).setView(input)
          .setNegativeButton("Cancel",null).setPositiveButton(editing?"Save as text":"Save",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String value=input.getText().toString();
            if(value.equals(original)&&editing){dialog.dismiss();return;}
            if(value.trim().isEmpty()){input.setError(editing?"Use Clear cell to remove the contents":"Enter text or a barcode number");return;}
            if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>2048
                ||value.chars().anyMatch(c->c<32||c==127)){input.setError("Use one line, up to 2,048 bytes");return;}
            dialog.dismiss();write(t,value,editing,false);
        }));
        input.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
    }
    private void send(String barcode){send(barcode,true);}
    private void send(String barcode,boolean fromCamera){
        Target t=selected;if(t==null||busy)return;
        if(barcode.isEmpty()){toast("Barcode is empty");return;}
        if(t.occupied){
            new AlertDialog.Builder(this).setTitle("Replace "+t.label()+"?")
              .setMessage("Current value: "+(t.text.isEmpty()?"Formula or blank-looking value":t.text)+"\n\nNew barcode: "+barcode)
              .setNegativeButton("Cancel",null).setPositiveButton("Replace",(d,w)->write(t,barcode,true,fromCamera)).show();
        }else write(t,barcode,false,fromCamera);
    }
    private void recordSaved(Target t,String value){
        receipt="Saved to "+t.label()+" · "+value;
        getPreferences(MODE_PRIVATE).edit().putString("receipt",receipt).putString("receiptBook",workbookKey).apply();
    }
    private void write(Target t,String barcode,boolean replace,boolean fromCamera){
        if(workbookKey.isEmpty()){toast("Update the Windows receiver before saving.");return;}
        recoveryTarget=t;recoveryText=barcode;recoveryBook=workbookKey;persistWork();
        JSONObject q=cellQuery("write",t.sheet,t.row,t.col);
        try{q.put("token",t.token).put("barcode",barcode).put("replace",replace).put("workbookId",workbookKey);}catch(Exception ignored){}
        notice="Saving to "+t.label()+"…";request(q,result->{
            if(result.optBoolean("saved")){
                recoveryTarget=null;persistWork();recordSaved(t,barcode);
                boolean next=fromCamera&&advance&&t.row<maxRow;
                int destination=t.row+(next?1:0);
                if(destination<row||destination>=row+12){row=destination;offsetY=0;}
                else if(next)offsetY=Math.max(offsetY,(destination-row)*dp(49)-dp(98));
                loadRows("",destination,t.col,next);
            }else if(result.optBoolean("uncertain")){
                notice="No save confirmation. The code is kept on this phone.";render();
            }else{
                recoveryTarget=null;persistWork();
                notice=result.optString("error","Excel rejected the save.");
                if(result.optBoolean("conflict")){selected=null;loadRows(notice,t.row,t.col,false);}else render();
            }
        });render();
    }
    private void verifySingle(){
        if(busy||recoveryTarget==null||!draftMatches())return;
        Target t=recoveryTarget;String value=recoveryText;
        checkCell(t,value,result->{
            if(result.has("error")){notice=result.optString("error");render();return;}
            if(result.optBoolean("matches")){
                recordSaved(t,value);recoveryTarget=null;persistWork();loadRows("Found the expected text in Excel.",t.row,t.col,false);return;
            }
            new AlertDialog.Builder(this).setTitle("Excel does not contain the scanned value")
                .setMessage("Kept on this phone: "+value+"\nCell: "+t.label())
                .setNegativeButton("Keep for later",null).setNeutralButton("Discard",(d,w)->{recoveryTarget=null;persistWork();loadRows();})
                .setPositiveButton("Review retry",(d,w)->{
                    Target current=new Target(t.sheet,t.row,t.col,result);
                    if(!current.token.equals(t.token)){
                        notice="The cell changed. Retry is disabled to protect the new value.";render();return;
                    }
                    new AlertDialog.Builder(this).setTitle("Retry "+t.label()+"?").setMessage(value)
                        .setNegativeButton("Cancel",null).setPositiveButton("Retry",(e,k)->write(current,value,current.occupied,false)).show();
                }).show();
        });
    }
    private void checkCell(Target t,String value,Answer callback){
        JSONObject q=cellQuery("verify",t.sheet,t.row,t.col);
        try{q.put("barcode",value).put("workbookId",workbookKey);}catch(JSONException ignored){}
        notice="Checking "+t.label()+"…";request(q,callback);render();
    }
    private String batchBook="";
    private boolean draftMatches(){
        return !workbookKey.isEmpty()&&(batch==null||workbookKey.equals(batchBook))
            &&(recoveryTarget==null||workbookKey.equals(recoveryBook));
    }
    private JSONObject encodeTarget(Target t)throws JSONException{
        return new JSONObject().put("sheet",t.sheet).put("row",t.row).put("col",t.col)
            .put("token",t.token).put("text",t.text).put("occupied",t.occupied);
    }
    private Target decodeTarget(JSONObject t){
        return t==null?null:new Target(t.optString("sheet"),t.optInt("row"),t.optInt("col"),t);
    }
    private void persistWork(){
        try{
            JSONObject j=new JSONObject();
            if(recoveryTarget!=null)j.put("target",encodeTarget(recoveryTarget)).put("value",recoveryText).put("book",recoveryBook);
            if(batch!=null){
                JSONArray values=new JSONArray();
                for(BatchPlan.Entry<Target> e:batch.entries){
                    JSONObject item=new JSONObject().put("value",e.code.value).put("format",e.code.format)
                        .put("saved",e.saved).put("check",e.check).put("blocked",e.blocked).put("error",e.error);
                    if(e.target!=null)item.put("target",encodeTarget(e.target));
                    values.put(item);
                }
                j.put("batch",values).put("batchBook",batchBook);
                if(deviceAnchor!=null)j.put("anchor",encodeTarget(deviceAnchor));
            }
            getPreferences(MODE_PRIVATE).edit().putString("draft",j.toString()).commit();
        }catch(JSONException ignored){}
    }
    private void restoreWork(){
        try{
            JSONObject j=new JSONObject(getPreferences(MODE_PRIVATE).getString("draft","{}"));
            recoveryTarget=decodeTarget(j.optJSONObject("target"));recoveryText=j.optString("value");recoveryBook=j.optString("book");
            JSONArray values=j.optJSONArray("batch");
            if(values!=null){
                ArrayList<BatchScan.Code> codes=new ArrayList<>();
                for(int a=0;a<values.length();a++){JSONObject item=values.getJSONObject(a);codes.add(new BatchScan.Code(item.getString("value"),item.getString("format"),null));}
                batch=new BatchPlan<>(codes);batchBook=j.optString("batchBook");
                for(int a=0;a<values.length();a++){
                    JSONObject item=values.getJSONObject(a);BatchPlan.Entry<Target> e=batch.entries.get(a);
                    e.target=decodeTarget(item.optJSONObject("target"));e.saved=item.optBoolean("saved");e.check=item.optBoolean("check");e.blocked=item.optBoolean("blocked");e.error=item.optString("error");
                }
                deviceAnchor=decodeTarget(j.optJSONObject("anchor"));
            }
        }catch(JSONException ignored){}
    }
    private void scanMenu(){
        if(busy)return;
        new AlertDialog.Builder(this).setTitle("Batch scanning")
          .setItems(new String[]{"Assign barcodes to cells","One device, one row","Configure device columns"},(d,k)->{
              if(workbookKey.isEmpty()){toast("Update the Windows receiver before scanning batches.");return;}
              if(k==0){deviceAnchor=null;deviceSnapshot=null;openScanner(false,true);}
              else if(k==2)configureColumns();
              else if(selected==null)toast("Select a cell on the device row first.");
              else{deviceAnchor=selected;deviceSnapshot=null;openScanner(false,true);}
          }).show();
    }
    private String columnKey(){return "columns:"+workbookKey+":"+sheet;}
    private String[] deviceColumns(){return getPreferences(MODE_PRIVATE).getString(columnKey(),"A,B,C").split(",");}
    private int columnNumber(String s){
        int result=0;if(!s.matches("[A-Z]{1,3}"))return 0;
        for(int i=0;i<s.length();i++)result=26*result+s.charAt(i)-'A'+1;
        return result<=maxCol?result:0;
    }
    private void configureColumns(){
        LinearLayout layout=new LinearLayout(this);layout.setOrientation(1);String[] old=deviceColumns();
        String[] names={"Model","Serial","MAC"}; EditText[] fields=new EditText[3];
        for(int i=0;i<3;i++){
            fields[i]=new EditText(this);fields[i].setSingleLine();fields[i].setHint(names[i]+" column");fields[i].setContentDescription(names[i]+" column");fields[i].setText(old[i]);layout.addView(fields[i]);
        }
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Device columns for "+sheet).setMessage("Enter three different Excel column letters.").setView(layout)
          .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String[] out=new String[3];Set<String> used=new HashSet<>();
            for(int i=0;i<3;i++){out[i]=fields[i].getText().toString().trim().toUpperCase(Locale.ROOT);if(columnNumber(out[i])==0||!used.add(out[i])){fields[i].setError("Enter a different valid column");return;}}
            getPreferences(MODE_PRIVATE).edit().putString(columnKey(),String.join(",",out)).apply();dialog.dismiss();
        }));dialog.show();
    }
    private void assignDevice(BatchPlan.Entry<Target> entry){
        Target anchor=deviceAnchor;
        if(anchor==null)return;
        String[] columns=getPreferences(MODE_PRIVATE).getString("columns:"+workbookKey+":"+anchor.sheet,"A,B,C").split(",");
        String[] names={"Model · "+columns[0]+anchor.row,"Serial · "+columns[1]+anchor.row,"MAC · "+columns[2]+anchor.row};
        new AlertDialog.Builder(this).setTitle("Assign to "+anchor.sheet+" row "+anchor.row).setItems(names,(d,k)->{
            int c=columnNumber(columns[k]);
            request(cellQuery("preview",anchor.sheet,anchor.row,c),res->{
                JSONArray lines=res.optJSONArray("rows"),one=lines==null?null:lines.optJSONArray(0);
                JSONObject cell=one==null?null:one.optJSONObject(0);
                if(cell==null){toast(res.optString("error","Could not load cell"));render();return;}
                assigning=entry;assignCell(new Target(anchor.sheet,anchor.row,c,cell));assigning=null;render();
            });render();
        }).show();
    }
    private void assignCell(Target t){
        BatchPlan.Entry<Target> entry=assigning;
        Runnable set=()->{
            if(!batch.assign(entry,t,(a,b)->a.row==b.row&&a.col==b.col&&a.sheet.equalsIgnoreCase(b.sheet))){
                toast("A different barcode already uses "+t.label()+". Choose another cell.");return;
            }
            assigning=null;persistWork();render();
        };
        if(t.occupied)new AlertDialog.Builder(this).setTitle("Replace "+t.label()+"?")
            .setMessage("Current value: "+(t.text.isEmpty()?"Formula or blank-looking value":t.text)+"\n\nNew barcode: "+entry.code.value)
            .setNegativeButton("Choose another",null).setPositiveButton("Allow replacement",(d,w)->set.run()).show();
        else set.run();
    }
    private void renderBatch(){
        root.addView(button("Connection",()->connectionMenu()));
        root.addView(label(batch.entries.size()+" code"+(batch.entries.size()==1?"":"s")+" found",20));
        root.addView(label(batchNotice.isEmpty()?"Choose cells for the codes you want. Done saves those codes and skips the rest.":batchNotice,14));
        if(deviceAnchor!=null){
            root.addView(label("Device row: "+deviceAnchor.sheet+" / "+deviceAnchor.row,14));
            if(deviceSnapshot!=null){
                List<BatchScan.Code> codes=new ArrayList<>();
                for(BatchPlan.Entry<Target> e:batch.entries)codes.add(e.code);
                SnapshotView snapshot=new SnapshotView(deviceSnapshot,codes,deviceRotation,index->{
                    if(busy||batchSaving)return;
                    BatchPlan.Entry<Target> e=batch.entries.get(index);
                    if(e.check)verifyBatch(e);else if(!e.saved)assignDevice(e);
                });
                root.addView(snapshot,new LinearLayout.LayoutParams(-1,0,1));
            }
        }
        ScrollView scroll=new ScrollView(this);
        scroll.setOnScrollChangeListener((v,x,y,a,b)->batchY=y);
        final int savedY=batchY;scroll.post(()->scroll.scrollTo(0,savedY));
        LinearLayout list=new LinearLayout(this);list.setOrientation(1);scroll.addView(list);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        int i=0;
        for(BatchPlan.Entry<Target> e:batch.entries){
            LinearLayout card=new LinearLayout(this);card.setOrientation(1);card.setBackgroundColor(Color.WHITE);
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(0,0,0,dp(8));list.addView(card,p);
            TextView name=label((++i)+". "+e.code.value,17);name.setTextIsSelectable(true);card.addView(name);
            String destination=e.saved?"Saved to "+e.target.label():e.target==null?"Not selected":e.check?"Check Excel: "+e.target.label():!e.error.isEmpty()?"Not sent: "+e.target.label():"Will "+(e.target.occupied?"replace ":"write to ")+e.target.label();
            card.addView(label(e.code.format+" · "+destination,14));
            if(!e.error.isEmpty())card.addView(label(e.error,14));
            if(!e.saved){
                LinearLayout line=line();
                Button choose=button(e.check?"Check Excel":e.target==null?(deviceAnchor==null?"Choose cell":"Choose field"):"Change assignment",()->{
                    if(busy||batchSaving)return;
                    if(e.check)verifyBatch(e);
                    else if(deviceAnchor!=null)assignDevice(e);
                    else{assigning=e;loadRows();}
                });
                choose.setEnabled(!busy&&!batchSaving);flex(line,choose);
                if(e.target!=null&&!e.check){
                    Button clear=button("Remove assignment",()->{batch.clear(e);persistWork();render();});
                    clear.setEnabled(!busy&&!batchSaving);flex(line,clear);
                }
                card.addView(line);
            }
        }
        LinearLayout actions=line();
        Button discard=button("Cancel",()->finishBatch());
        Button done=button("Done",()->{
            if(batch.pending()==0){exitBatch();return;}
            if(batch.hasChecks()||batch.hasBlocked()){toast("Check uncertain writes and review changed cells before continuing.");return;}
            batchSaving=true;batchNotice="Saving selected codes…";saveNext();
        });
        discard.setEnabled(!busy&&!batchSaving);
        done.setEnabled(!busy&&!batchSaving);
        flex(actions,discard);flex(actions,done);root.addView(actions);
        root.addView(label(batch.pending()==1?"1 code selected":batch.pending()+" codes selected",13));
    }
    private void exitBatch(){
        batch=null;assigning=null;deviceAnchor=null;deviceSnapshot=null;persistWork();loadRows();
    }
    private void finishBatch(){
        if(batchSaving||busy)return;
        if(batch.pending()>0)new AlertDialog.Builder(this).setTitle("Discard unsaved assignments?")
            .setMessage("Any codes already saved in Excel will stay there.")
            .setNegativeButton("Keep reviewing",null).setPositiveButton("Discard",(d,w)->exitBatch()).show();
        else exitBatch();
    }
    private void saveNext(){
        BatchPlan.Entry<Target> e=batch.next();
        if(e==null){
            int count=0;for(BatchPlan.Entry<Target> entry:batch.entries)if(entry.saved)count++;
            batchSaving=false;batch=null;assigning=null;deviceAnchor=null;deviceSnapshot=null;persistWork();
            loadRows(count==1?"Saved 1 barcode.":"Saved "+count+" barcodes.");return;
        }
        Target t=e.target;
        JSONObject q=cellQuery("write",t.sheet,t.row,t.col);
        try{q.put("token",t.token).put("barcode",e.code.value).put("replace",t.occupied).put("workbookId",workbookKey);}catch(Exception ignored){}
        e.check=true;persistWork();
        request(q,res->{
            if(res.optBoolean("saved")){e.saved=true;e.check=false;recordSaved(t,e.code.value);persistWork();saveNext();return;}
            e.check=res.optBoolean("uncertain");persistWork();
            e.error=t.label()+": "+res.optString("error","Excel did not confirm the save.");
            batchNotice="Stopped on a save error. Confirmed saves are marked below. Check Excel before reassigning the failed code.";
            if(res.optBoolean("conflict"))batch.block(e);
            batchSaving=false;persistWork();render();
        });render();
    }
    private void verifyBatch(BatchPlan.Entry<Target> e){
        checkCell(e.target,e.code.value,res->{
            if(res.has("error")){e.error=res.optString("error");render();return;}
            if(res.optBoolean("matches")){e.saved=true;e.check=false;e.error="";recordSaved(e.target,e.code.value);}
            else if(e.target.token.equals(res.optString("token"))){e.check=false;e.error="Not saved. Tap Done to retry.";}
            else{e.check=false;e.error="Cell changed. Review or change the assignment before retrying.";batch.block(e);}
            persistWork();render();
        });
    }
    private void openScanner(boolean pair){openScanner(pair,false);}
    private void openScanner(boolean pair,boolean multi){
        if(busy||(!pair&&!multi&&selected==null))return;
        pairing=pair;batchCamera=multi;captureInProgress=false;
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.CAMERA},1);return;}
        scanning=true;final int id=++scanId;base();
        root.addView(label(pair?"Point at the PC pairing QR":multi?"Fit all barcodes in the frame, then capture":"Scan to "+selected.label(),17));
        cameraStatus=label("",14);cameraStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);root.addView(cameraStatus);
        root.addView(button("Flashlight",()->toggleTorch()));
        SurfaceView surface=new SurfaceView(this);root.addView(surface,new LinearLayout.LayoutParams(-1,0,1));
        if(multi){
            Button capture=button("Capture barcodes",()->{if(!captureInProgress&&camera!=null){captureInProgress=true;cameraStatus.setText("Reading labels…");frame(id);}});
            root.addView(capture);
        }
        root.addView(button("Cancel",()->{stopCamera();scanning=false;render();}));
        surface.getHolder().addCallback(new SurfaceHolder.Callback(){
            public void surfaceCreated(SurfaceHolder h){
                if(id!=scanId||!scanning)return;
                try{
                    Camera.CameraInfo info=new Camera.CameraInfo();int index=-1;
                    for(int i=0;i<Camera.getNumberOfCameras();i++){Camera.getCameraInfo(i,info);if(info.facing==Camera.CameraInfo.CAMERA_FACING_BACK){index=i;break;}}
                    if(index<0)throw new IOException();camera=Camera.open(index);
                    previewRotation=info.orientation;camera.setDisplayOrientation(info.orientation);
                    Camera.Parameters p=camera.getParameters();
                    if(p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                    Camera.Size best=null;
                    for(Camera.Size z:p.getSupportedPreviewSizes())
                        if(best==null||Math.abs(z.width-(multi?1920:1280))<Math.abs(best.width-(multi?1920:1280)))best=z;
                    if(best!=null)p.setPreviewSize(best.width,best.height);
                    camera.setParameters(p);camera.setPreviewDisplay(h);camera.startPreview();if(!multi)frame(id);
                }catch(Exception e){stopCamera();scanning=false;render();toast("The rear camera is not available.");}
            }
            public void surfaceChanged(SurfaceHolder h,int f,int x,int y){}
            public void surfaceDestroyed(SurfaceHolder h){if(id==scanId)stopCamera();}
        });
    }
    private void frame(int id){
        if(camera==null||id!=scanId)return;
        camera.setOneShotPreviewCallback((data,c)->{
            if(id!=scanId)return;
            if(data==null){captureInProgress=false;if(!batchCamera)frame(id);return;}
            Camera.Size size=c.getParameters().getPreviewSize();
            final boolean multi=batchCamera;
            decoder.execute(()->{
                if(multi){
                    List<BatchScan.Code> codes;
                    try{codes=BatchScan.read(data,size.width,size.height);}catch(RuntimeException e){codes=Collections.emptyList();}
                    final List<BatchScan.Code> result=codes;
                    final android.graphics.Bitmap image=deviceAnchor!=null&&!result.isEmpty()?makeSnapshot(data,size.width,size.height):null;
                    final int rotation=previewRotation;
                    runOnUiThread(()->{
                        if(id!=scanId||!scanning)return;
                        captureInProgress=false;
                        if(result.isEmpty()){cameraStatus.setText("No codes found. Move closer or turn on the flashlight.");return;}
                        stopCamera();scanning=false;batch=new BatchPlan<>(result);deviceSnapshot=image;deviceRotation=rotation;batchBook=workbookKey;batchY=0;batchNotice="";persistWork();render();
                    });
                    return;
                }
                String value=decode(data,size.width,size.height);
                if(value==null&&id==scanId){
                    byte[] rotated=new byte[size.width*size.height];
                    for(int y=0;y<size.height;y++)for(int x=0;x<size.width;x++)rotated[x*size.height+size.height-1-y]=data[y*size.width+x];
                    value=decode(rotated,size.height,size.width);
                }
                if(!pairing&&id==scanId){
                    if(value==null){
                        Result skewed=AngleScan.scan(data,size.width,size.height,true,Collections.emptySet(),Collections.emptyList());
                        if(skewed!=null)value=skewed.getText();
                    }
                    if(value!=null){
                        runOnUiThread(()->{if(id==scanId&&scanning)cameraStatus.setText("Reading labels…");});
                        List<BatchScan.Code> codes=BatchScan.read(data,size.width,size.height);
                        if(codes.size()>1){
                            android.graphics.Bitmap snap=makeSnapshot(data,size.width,size.height);
                            int rotation=previewRotation;
                            runOnUiThread(()->{if(id==scanId&&scanning){stopCamera();scanning=false;showPicker(snap,codes,rotation);}});
                            return;
                        }
                        if(codes.size()==1)value=codes.get(0).value;
                    }
                }
                final String found=pairing&&!valueOrEmpty(value).startsWith("https://")?null:value;
                runOnUiThread(()->{
                    if(id!=scanId||!scanning)return;
                    if(found==null){frame(id);return;}
                    stopCamera();scanning=false;render();
                    if(pairing)acceptPair(found);else send(found);
                });
            });
        });
    }
    private android.graphics.Bitmap makeSnapshot(byte[] data,int width,int height){
        int[] pixels=new int[width*height];
        for(int i=0;i<pixels.length;i++){int gray=data[i]&255;pixels[i]=0xff000000|gray*0x010101;}
        return android.graphics.Bitmap.createBitmap(pixels,width,height,android.graphics.Bitmap.Config.ARGB_8888);
    }
    private void toggleTorch(){
        if(camera==null)return;
        try{
            Camera.Parameters p=camera.getParameters();
            List<String> modes=p.getSupportedFlashModes();
            if(modes==null||!modes.contains(Camera.Parameters.FLASH_MODE_TORCH)){toast("Flashlight not available");return;}
            boolean on=!Camera.Parameters.FLASH_MODE_TORCH.equals(p.getFlashMode());
            p.setFlashMode(on?Camera.Parameters.FLASH_MODE_TORCH:Camera.Parameters.FLASH_MODE_OFF);
            camera.setParameters(p);cameraStatus.setText(on?"Flashlight on":"Flashlight off");
        }catch(RuntimeException ex){toast("Flashlight unavailable");}
    }
    private void showPicker(android.graphics.Bitmap snap,List<BatchScan.Code> codes,int rotation){
        pickingCode=true;pickerChoice=-1;base();
        root.addView(label("Choose a barcode for "+selected.label(),20));
        root.addView(label("Tap a highlight or choose a value below.",14));
        SnapshotView picture=new SnapshotView(snap,codes,rotation,index->selectSnapshotCode(activePicture,codes,index));
        activePicture=picture;
        root.addView(picture,new LinearLayout.LayoutParams(-1,0,2));
        ScrollView scroll=new ScrollView(this);LinearLayout list=new LinearLayout(this);list.setOrientation(1);scroll.addView(list);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        for(int i=0;i<codes.size();i++){
            BatchScan.Code code=codes.get(i);
            final int index=i;
            Button choose=button((i+1)+". "+code.value+"  ·  "+code.format,()->selectSnapshotCode(picture,codes,index));
            choose.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);list.addView(choose);
        }
        LinearLayout controls=line();
        flex(controls,button("Cancel",()->{pickingCode=false;activePicture=null;render();}));
        flex(controls,button("Rescan",()->{pickingCode=false;activePicture=null;openScanner(false);}));
        root.addView(controls);
        pickerAccept=button("Use this code",()->{if(pickerChoice>=0)chooseSnapshotCode(codes.get(pickerChoice));});
        pickerAccept.setEnabled(false);root.addView(pickerAccept);
    }
    private void selectSnapshotCode(SnapshotView picture,List<BatchScan.Code> codes,int index){
        pickerChoice=index;pickerAccept.setText("Use "+codes.get(index).value);pickerAccept.setContentDescription("Use this code: "+codes.get(index).value+" for "+selected.label());
        pickerAccept.setEnabled(true);picture.invalidate();
    }
    private void chooseSnapshotCode(BatchScan.Code code){if(pickingCode){pickingCode=false;activePicture=null;render();send(code.value);}}
    private final class SnapshotView extends View {
        final android.graphics.Bitmap snap;
        final List<BatchScan.Code> codes;
        final android.graphics.Matrix map=new android.graphics.Matrix();
        final List<android.graphics.RectF> locations=new ArrayList<>();
        final android.graphics.Paint paint=new android.graphics.Paint(3);
        final int rotation;
        final java.util.function.IntConsumer onPick;
        SnapshotView(android.graphics.Bitmap snap,List<BatchScan.Code> codes,int rotation,java.util.function.IntConsumer onPick){
            super(MainActivity.this);this.snap=snap;this.codes=codes;this.rotation=rotation;this.onPick=onPick;
            setContentDescription("Frozen camera frame with numbered barcode highlights. Choose a value below.");
        }
        @Override protected void onDraw(android.graphics.Canvas canvas){
            canvas.drawColor(0xff182626);
            map.setRotate(rotation);
            android.graphics.RectF photo=new android.graphics.RectF(0,0,snap.getWidth(),snap.getHeight());
            map.mapRect(photo);
            map.postTranslate(-photo.left,-photo.top);
            float scale=Math.min(getWidth()/photo.width(),getHeight()/photo.height());
            map.postScale(scale,scale);
            map.postTranslate((getWidth()-photo.width()*scale)/2,(getHeight()-photo.height()*scale)/2);
            paint.setStyle(android.graphics.Paint.Style.FILL);canvas.drawBitmap(snap,map,paint);
            locations.clear();
            for(int i=0;i<codes.size();i++){
                BatchScan.Code code=codes.get(i);
                if(!code.located()){locations.add(null);continue;}
                float[] pts=new float[code.points.length*2];
                for(int j=0;j<code.points.length;j++){pts[j*2]=code.points[j].getX();pts[j*2+1]=code.points[j].getY();}
                map.mapPoints(pts);
                float l=pts[0],r=l,t=pts[1],b=t;
                for(int j=2;j<pts.length;j+=2){l=Math.min(l,pts[j]);r=Math.max(r,pts[j]);t=Math.min(t,pts[j+1]);b=Math.max(b,pts[j+1]);}
                android.graphics.RectF box=new android.graphics.RectF(l-dp(10),t-dp(10),r+dp(10),b+dp(10));
                locations.add(box);
                paint.setColor(pickerChoice==i?0x7036eaa7:0x3826e1a2);canvas.drawRoundRect(box,dp(5),dp(5),paint);
                paint.setStyle(android.graphics.Paint.Style.STROKE);paint.setColor(0xff36eaa7);paint.setStrokeWidth(dp(2));
                canvas.drawRoundRect(box,dp(5),dp(5),paint);
                paint.setStyle(android.graphics.Paint.Style.FILL);canvas.drawCircle(box.left+dp(9),box.top+dp(9),dp(10),paint);
                paint.setColor(0xff0f2018);paint.setTextSize(dp(12));paint.setTextAlign(android.graphics.Paint.Align.CENTER);
                canvas.drawText(""+(i+1),box.left+dp(9),box.top+dp(13),paint);
            }
        }
        @Override public boolean onTouchEvent(android.view.MotionEvent event){
            if(event.getAction()==android.view.MotionEvent.ACTION_UP){
                int hit=-1;float best=Float.MAX_VALUE;
                for(int i=0;i<locations.size();i++){
                    android.graphics.RectF box=locations.get(i);
                    if(box!=null&&box.contains(event.getX(),event.getY())){
                        float d=(float)Math.hypot(box.centerX()-event.getX(),box.centerY()-event.getY());
                        if(d<best){best=d;hit=i;}
                    }
                }
                if(hit>=0){performClick();onPick.accept(hit);}
            }
            return true;
        }
        @Override public boolean performClick(){super.performClick();return true;}
    }
    private static String valueOrEmpty(String s){return s==null?"":s;}
    private String decode(byte[] b,int w,int h){
        try{
            PlanarYUVLuminanceSource src=new PlanarYUVLuminanceSource(b,w,h,0,0,w,h,false);
            return reader.decodeWithState(new BinaryBitmap(new com.google.zxing.common.HybridBinarizer(src))).getText();
        }catch(Exception e){return null;}finally{reader.reset();}
    }
    private void stopCamera(){scanId++;if(camera!=null){try{camera.setOneShotPreviewCallback(null);camera.stopPreview();}catch(Exception ignored){}camera.release();camera=null;}}
}
