package com.eternal.remote.controller

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.widget.ImageView
import android.graphics.BitmapFactory
import android.util.Base64
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricPrompt
import androidx.biometric.BiometricManager
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import org.json.JSONObject
import org.webrtc.SurfaceViewRenderer
import java.net.HttpURLConnection
import java.net.URL
import java.io.OutputStreamWriter
import java.util.concurrent.Executors

private val Black=Color(0xFF080808)
private val Panel=Color(0xFF171512)
private val Gold=Color(0xFFD6B15E)
private val Muted=Color(0xFFAAA18E)
private val White=Color(0xFFF7F1E5)
private const val API="https://eternal-remote-api.onrender.com"
private val io=Executors.newSingleThreadExecutor()

class MainActivity: FragmentActivity(){
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);setContent{App(this)}}
}
@Composable
private fun App(activity:FragmentActivity){
 var page by remember{mutableStateOf("Login")}
 var username by remember{mutableStateOf("")}
 var password by remember{mutableStateOf("")}
 var status by remember{mutableStateOf("Not signed in")}
 var sessionLocked by remember{mutableStateOf(false)}
 var busy by remember{mutableStateOf(false)}
 var token by remember{mutableStateOf("")}
 var locationText by remember{mutableStateOf("Location not shared")}
 var photoUri by remember{mutableStateOf(activity.getSharedPreferences("awy_profile", Context.MODE_PRIVATE).getString("photo_uri", "").orEmpty())}
 var photoGallery by remember{mutableStateOf(listOf<JSONObject>())}
 var photoStatus by remember{mutableStateOf("Shared Gallery not loaded")}
 var consent by remember{mutableStateOf(false)}
 var incomingConsent by remember{mutableStateOf(false)}
 var pairCode by remember{mutableStateOf("")}
 var pairStatus by remember{mutableStateOf("Not paired")}
 var latitude by remember{mutableStateOf<Double?>(null)}
 var longitude by remember{mutableStateOf<Double?>(null)}
 var partnerLatitude by remember{mutableStateOf<Double?>(null)}
 var partnerLongitude by remember{mutableStateOf<Double?>(null)}
 var callStatus by remember{mutableStateOf("Sign in to enable calls")}
 var incomingCall by remember{mutableStateOf(false)}
 var incomingVideoCall by remember{mutableStateOf(false)}
 var remoteVideoRenderer by remember{mutableStateOf<SurfaceViewRenderer?>(null)}
 var callAction by remember{mutableStateOf("")}
 val callCoordinator = remember(activity) {
   CallCoordinator(activity,
     { offer -> activity.runOnUiThread { incomingCall = true; incomingVideoCall = offer.contains("m=video") } },
     { message -> activity.runOnUiThread {
       callStatus = message
       val acceptedOrFinished = message.contains("accepted", ignoreCase=true) ||
         message.contains("rejected", ignoreCase=true) ||
         message.contains("ended", ignoreCase=true) ||
         message.contains("CLOSED", ignoreCase=true)
       val callClosed = message.contains("rejected", ignoreCase=true) ||
         message.contains("ended", ignoreCase=true) ||
         message.contains("CLOSED", ignoreCase=true)
       if(acceptedOrFinished) { incomingCall = false; incomingVideoCall = false }
       // Dispose the AndroidView when its renderer has been released by CallEngine.
       if(callClosed && page=="Live Camera & Video Call") page="Home"
     } }
   )
 }
 val microphonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
   if(!granted) { callAction=""; callStatus = "Microphone permission denied; call was not started" }
   else {
     try {
       if(callAction=="accept") callCoordinator.acceptIncoming(false)
       else if(callAction=="call") callCoordinator.callPartner(false)
       else if(callAction=="video_accept") callCoordinator.acceptIncoming(true)
       else if(callAction=="video_call") callCoordinator.callPartner(true)
       callAction=""
     } catch(error:Exception) { callStatus="Call error: ${error.message}" }
   }
 }
 val cameraPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
  if(granted) microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
  else {callAction="";callStatus="Camera permission denied; video call not started"}
 }
 LaunchedEffect(token) {
   if(token.isNotBlank()) {
     try { callCoordinator.startListening(token) }
     catch(error:Exception) { callStatus="Call service error: ${error.message}" }
   }
 }
 DisposableEffect(callCoordinator) {
   onDispose { callCoordinator.attachRemoteRenderer(null); callCoordinator.close() }
 }
 DisposableEffect(page,callCoordinator) {
   onDispose {
     if(page=="Live Camera & Video Call") {
       callCoordinator.attachRemoteRenderer(null)
       remoteVideoRenderer=null
     }
   }
 }
 val context=activity
 // Foreground-only live location: runs only while the user is on Travel Companion
 // and has explicitly enabled sharing. No background service is created.
 DisposableEffect(consent,page,token){
  var listener:LocationListener?=null
  if(consent && page=="Travel Companion" && token.isNotBlank() &&
     (ContextCompat.checkSelfPermission(activity,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED ||
      ContextCompat.checkSelfPermission(activity,Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED)){
   try{
    val lm=activity.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    val provider=if(lm.isProviderEnabled(LocationManager.GPS_PROVIDER))LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER
    listener=object:LocationListener{
     override fun onLocationChanged(location:Location){
      latitude=location.latitude;longitude=location.longitude
      locationText="Updating shared location while this screen is open…"
      io.execute{
       try{
        authorizedRequest("POST","/location/share",token,JSONObject().put("latitude",location.latitude).put("longitude",location.longitude))
        activity.runOnUiThread{if(consent && page=="Travel Companion")locationText="Live location updated"}
       }catch(error:Exception){
        // The server rejects points outside Myanmar and does not store them.
        try{authorizedRequest("DELETE","/location/share",token,null)}catch(_:Exception){}
        activity.runOnUiThread{if(consent && page=="Travel Companion")locationText="Location unavailable or outside the supported Myanmar boundary"}
       }
      }
     }
     @Deprecated("Deprecated in Android API")
     override fun onStatusChanged(provider:String?,status:Int,extras:Bundle?){}
     override fun onProviderEnabled(provider:String){}
     override fun onProviderDisabled(provider:String){locationText="Location provider disabled"}
    }
    @Suppress("MissingPermission")
    lm.requestLocationUpdates(provider,15000L,25f,listener!!)
   }catch(error:Exception){locationText="Live location unavailable: ${error.message}"}
  }
  onDispose{
   try{if(listener!=null)(activity.getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(listener!!)}catch(_:Exception){}
  }
 }
 val photoPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
   if(uri!=null){
    try{
     activity.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
     photoUri=uri.toString()
     activity.getSharedPreferences("awy_profile", Context.MODE_PRIVATE).edit().putString("photo_uri",photoUri).apply()
    }catch(error:Exception){status="Photo access could not be saved: ${error.message}"}
   }
  }
 val locationPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){grants->
   if(grants[Manifest.permission.ACCESS_FINE_LOCATION]==true||grants[Manifest.permission.ACCESS_COARSE_LOCATION]==true){
     try{
       val lm=context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
       val provider=if(lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER
       @Suppress("MissingPermission")
       val loc=lm.getLastKnownLocation(provider)
       if(loc!=null){latitude=loc.latitude;longitude=loc.longitude}
       locationText=if(loc!=null) "Current device location: %.5f, %.5f".format(loc.latitude,loc.longitude) else "Permission granted. Open Location services and try again."
     }catch(_:Exception){locationText="Unable to read location"}
   }else locationText="Location permission denied"
 }
 BackHandler(page!="Login"){if(page=="Locked" || page!="Home")page="Home" else page="Login"}
 MaterialTheme(colorScheme=darkColorScheme(primary=Gold,background=Black,surface=Panel,onPrimary=Black,onBackground=White,onSurface=White)){
  Surface(Modifier.fillMaxSize(),color=Black){
   Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)){
    Text("AS YOU WISH",color=Gold,fontSize=27.sp,fontWeight=FontWeight.ExtraBold,letterSpacing=3.sp)
    Text("PRIVATE CONNECTION  •  ကိုယ်ပိုင်ချိတ်ဆက်မှု",color=Muted,fontSize=12.sp,letterSpacing=.4.sp)
    Spacer(Modifier.height(22.dp))
    if(page=="Login"){
     Spacer(Modifier.height(28.dp))
     PanelBox {
      Text("PRIVATE ACCESS  •  လုံခြုံသောဝင်ရောက်မှု",color=Gold,fontWeight=FontWeight.Bold,letterSpacing=1.sp,fontSize=12.sp)
      Text("Welcome to AS YOU WISH",color=White,fontSize=25.sp,fontWeight=FontWeight.Bold)
      Text("Your private space, connected securely.\nသီးသန့်လုံခြုံသော ချိတ်ဆက်မှုနေရာ",color=Muted,fontSize=14.sp,lineHeight=21.sp)
      Spacer(Modifier.height(10.dp))
      OutlinedTextField(username,{username=it},label={Text("Username • အသုံးပြုသူအမည်")},singleLine=true,modifier=Modifier.fillMaxWidth())
      OutlinedTextField(password,{password=it},label={Text("Password • စကားဝှက် (အနည်းဆုံး ၈ လုံး)")},visualTransformation=PasswordVisualTransformation(),singleLine=true,modifier=Modifier.fillMaxWidth())
      Spacer(Modifier.height(8.dp))
      Button(enabled=!busy,onClick={busy=true;io.execute{
       val result=try{auth("register",username,password)}catch(e:Exception){"Error: ${e.message}"}
       activity.runOnUiThread{status=result;busy=false}
      }},modifier=Modifier.fillMaxWidth()){Text(if(busy)"Please wait…" else "CREATE ACCOUNT")}
      Button(enabled=!busy,onClick={busy=true;io.execute{
       val result=try{login(username,password)}catch(e:Exception){"Error: ${e.message}"}
       activity.runOnUiThread{
        if(result.startsWith("Error"))status=result
        else{token=result;status="Signed in";page="Home"}
        busy=false
       }
      }},modifier=Modifier.fillMaxWidth()){Text("LOGIN SECURELY  •  လုံခြုံစွာဝင်ရန်")}
      Text(status,color=if(status.startsWith("Error"))Color(0xFFFF8A80) else Gold,fontSize=12.sp)
     }
     Spacer(Modifier.height(12.dp))
     Text("Protected access • Gold Black Edition",color=Muted,fontSize=11.sp)
    }else if(page=="Locked"){
     Text("SESSION LOCKED",color=Gold,fontSize=22.sp,fontWeight=FontWeight.Bold)
     Text("Authenticate on this device to return to your private connection.",color=Muted)
     Button(enabled=token.isNotBlank(),onClick={
      val prompt=BiometricPrompt(activity,ContextCompat.getMainExecutor(activity),object:BiometricPrompt.AuthenticationCallback(){
       override fun onAuthenticationSucceeded(result:BiometricPrompt.AuthenticationResult){sessionLocked=false;page="Home";status="Session unlocked on this device"}
       override fun onAuthenticationError(code:Int,msg:CharSequence){status="Unlock: $msg"}
      })
      prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("AS YOU WISH").setSubtitle("Unlock this app with fingerprint or device PIN").setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL).build())
     },modifier=Modifier.fillMaxWidth()){Text("UNLOCK WITH FINGERPRINT / PIN")}
    }else if(page=="Home"){
     Text("PRIVATE CONNECTION",color=Gold,fontSize=11.sp,fontWeight=FontWeight.Bold,letterSpacing=2.sp)
     Text("Welcome back",color=White,fontSize=25.sp,fontWeight=FontWeight.SemiBold)
     Row(verticalAlignment=Alignment.CenterVertically){
      Text("●",color=Gold,fontSize=10.sp)
      Spacer(Modifier.width(7.dp))
      Text(status,color=Muted,fontSize=12.sp)
     }
     if(token.isNotBlank())Button(onClick={sessionLocked=true;page="Locked"},modifier=Modifier.fillMaxWidth()){Text("LOCK PRIVATE SESSION")}
     OutlinedButton(enabled=token.isNotBlank(),onClick={
      val prompt=BiometricPrompt(activity,ContextCompat.getMainExecutor(activity),object:BiometricPrompt.AuthenticationCallback(){
       override fun onAuthenticationSucceeded(result:BiometricPrompt.AuthenticationResult){status="Fingerprint / PIN verified"}
       override fun onAuthenticationError(code:Int,msg:CharSequence){status="Biometric: $msg"}
      })
      prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("AS YOU WISH").setSubtitle("Verify with fingerprint or device PIN").setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL).build())
     },modifier=Modifier.fillMaxWidth()){Text("VERIFY FINGERPRINT / PIN")}
     Spacer(Modifier.height(14.dp))
     PanelBox {
      Text("SECURE DEVICE PAIRING",color=Gold,fontWeight=FontWeight.Bold,letterSpacing=1.sp)
      Text("Connect your second trusted device with a one-time code.",color=Muted,fontSize=12.sp)
      Text(pairStatus,color=White,fontSize=13.sp)
      Button(enabled=token.isNotBlank()&&!busy,onClick={busy=true;io.execute{
       val result=try{authorizedRequest("POST","/pair/create",token,JSONObject()).optString("pair_code")}catch(e:Exception){"Error: ${e.message}"}
       activity.runOnUiThread{if(result.startsWith("Error"))pairStatus=result else{pairCode=result;pairStatus="Share this one-time code with your other device"};busy=false}
      }},modifier=Modifier.fillMaxWidth()){Text("CREATE PAIRING CODE")}
      if(pairCode.isNotBlank())Text(pairCode,color=Gold,fontSize=30.sp,fontWeight=FontWeight.Bold,letterSpacing=6.sp)
      OutlinedTextField(pairCode,{pairCode=it.filter(Char::isDigit).take(6)},label={Text("Enter 6-digit code from other device")},singleLine=true,modifier=Modifier.fillMaxWidth())
      Button(enabled=token.isNotBlank()&&pairCode.length==6&&!busy,onClick={busy=true;io.execute{
       val result=try{authorizedRequest("POST","/pair/join",token,JSONObject().put("code",pairCode)).optString("message","Paired")}catch(e:Exception){"Error: ${e.message}"}
       activity.runOnUiThread{pairStatus=result;busy=false}
      }},modifier=Modifier.fillMaxWidth()){Text("JOIN OTHER DEVICE")}
      OutlinedButton(enabled=token.isNotBlank()&&!busy,onClick={busy=true;io.execute{
       val result=try{authorizedRequest("GET","/pair/status",token,null).let{if(it.optBoolean("paired"))"Paired with "+it.optString("partner_username") else "Not paired"}}catch(e:Exception){"Error: ${e.message}"}
       activity.runOnUiThread{pairStatus=result;busy=false}
      }},modifier=Modifier.fillMaxWidth()){Text("REFRESH CONNECTION")}
     }
     Spacer(Modifier.height(10.dp))
     Text("YOUR PRIVATE TOOLS",color=Gold,fontSize=11.sp,fontWeight=FontWeight.Bold,letterSpacing=2.sp)
     Feature("Travel Companion"){page="Travel Companion"}
     Feature("Two-Way Voice Call"){page="Two-Way Voice Call"}
     Feature("Live Camera & Video Call"){page="Live Camera & Video Call"}
     Feature("Custom Couple Photo"){page="Custom Couple Photo"}
     Feature("Privacy & Consent"){page="Privacy & Consent"}
     Text("Calls require both devices online; reliable mobile-network calling also needs TURN configuration.",color=Muted,fontSize=11.sp)
    }else{
     Text(page,color=Gold,fontSize=22.sp,fontWeight=FontWeight.Bold)
     Spacer(Modifier.height(14.dp))
     PanelBox {
      when(page){
       "Travel Companion"->{
        Text("Location sharing is opt-in.",color=White)
        Text(locationText,color=Muted)
        Button(onClick={locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION))},modifier=Modifier.fillMaxWidth()){Text("Grant location permission")}
        Button(onClick={
         if(consent){
          consent=false
          locationText="Stopping location sharing…"
          if(token.isNotBlank())io.execute{
           try{authorizedRequest("DELETE","/location/share",token,null);activity.runOnUiThread{locationText="Consent revoked. Server location deleted."}}
           catch(error:Exception){activity.runOnUiThread{locationText="Consent revoked. Could not confirm server deletion: ${error.message}"}}
          }
         }else consent=true
        },modifier=Modifier.fillMaxWidth()){Text(if(consent)"Revoke consent & stop sharing" else "I consent to share my location")}
        Text(if(consent)"Live sharing runs only while this screen is open and your consent remains enabled." else "Not sharing.",color=Gold)
        Button(enabled=consent&&token.isNotBlank()&&latitude!=null&&longitude!=null&&!busy,onClick={busy=true;io.execute{
         val result=try{authorizedRequest("POST","/location/share",token,JSONObject().put("latitude",latitude).put("longitude",longitude)).optString("shared").let{"Location shared with paired account"}}catch(e:Exception){"Error: ${e.message}"}
         activity.runOnUiThread{locationText=result;busy=false}
        }},modifier=Modifier.fillMaxWidth()){Text("Share current location")}

        Button(enabled=token.isNotBlank()&&!busy,onClick={busy=true;io.execute{
         val result=try{authorizedRequest("DELETE","/location/share",token,null); "Sharing stopped and server copy deleted"}catch(e:Exception){"Error: ${e.message}"}
         activity.runOnUiThread{consent=false;locationText=result;busy=false}
        }},modifier=Modifier.fillMaxWidth()){Text("STOP SHARING & DELETE LOCATION")}
        Button(enabled=token.isNotBlank()&&!busy,onClick={busy=true;io.execute{
         val response=try{authorizedRequest("GET","/location/latest",token,null)}catch(e:Exception){null}
         activity.runOnUiThread{
          if(response==null){locationText="Unable to retrieve partner location";partnerLatitude=null;partnerLongitude=null}
          else if(response.optBoolean("available")){
           partnerLatitude=response.optDouble("latitude");partnerLongitude=response.optDouble("longitude")
           locationText="Partner location received"
          }else{partnerLatitude=null;partnerLongitude=null;locationText="Partner has not shared a location"}
          busy=false
         }
        }},modifier=Modifier.fillMaxWidth()){Text("View partner's shared location")}
        Button(enabled=partnerLatitude!=null&&partnerLongitude!=null,onClick={
         val destination="google.navigation:q=${partnerLatitude},${partnerLongitude}"
         try{
          activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,Uri.parse(destination)).setPackage("com.google.android.apps.maps"))
         }catch(_:Exception){
          try{activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,Uri.parse("geo:${partnerLatitude},${partnerLongitude}?q=${partnerLatitude},${partnerLongitude}")))}
          catch(error:Exception){locationText="No compatible map app is available"}
         }
        },modifier=Modifier.fillMaxWidth()){Text("START VOICE NAVIGATION TO PARTNER")}
       }
       "Custom Couple Photo"->{
        Text("Choose a photo and send it securely to your paired device.",color=White)
        Button(onClick={photoPicker.launch(arrayOf("image/*"))},modifier=Modifier.fillMaxWidth()){Text("Choose photo")}
        if(photoUri.isNotBlank()){
         AndroidView(
          factory={ctx->ImageView(ctx).apply{adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER}},
          update={view->view.setImageURI(Uri.parse(photoUri))},
          modifier=Modifier.fillMaxWidth().height(200.dp)
         )
         Button(enabled=token.isNotBlank()&&!busy,onClick={
          busy=true;photoStatus="Sending photo…"
          io.execute{
           try{
            val bytes=activity.contentResolver.openInputStream(Uri.parse(photoUri))!!.use{it.readBytes()}
            if(bytes.isEmpty()||bytes.size>5_000_000)throw IllegalStateException("Choose an image smaller than 5 MB")
            val mime=activity.contentResolver.getType(Uri.parse(photoUri))?.takeIf{it in listOf("image/jpeg","image/png","image/webp","image/gif")} ?: "image/jpeg"
            val body=JSONObject().put("filename","photo_"+System.currentTimeMillis()).put("mime_type",mime).put("image_base64",Base64.encodeToString(bytes,Base64.NO_WRAP))
            authorizedRequest("POST","/photos/send",token,body)
            val response=authorizedRequest("GET","/photos/gallery",token,null)
            val items=response.optJSONArray("photos")
            val loaded=if(items==null) emptyList() else (0 until items.length()).map{items.getJSONObject(it)}
            activity.runOnUiThread{photoGallery=loaded;photoStatus="Photo sent to Shared Gallery";busy=false}
           }catch(error:Exception){activity.runOnUiThread{photoStatus="Send failed: ${error.message}";busy=false}}
          }
         },modifier=Modifier.fillMaxWidth()){Text("SEND TO SHARED GALLERY")}
        }else Text("No photo selected",color=Muted)
        Text(photoStatus,color=Gold,fontSize=12.sp)
        OutlinedButton(enabled=token.isNotBlank()&&!busy,onClick={
         busy=true
         io.execute{
          try{
           val response=authorizedRequest("GET","/photos/gallery",token,null)
           val items=response.optJSONArray("photos")
           val loaded=if(items==null) emptyList() else (0 until items.length()).map{items.getJSONObject(it)}
           activity.runOnUiThread{photoGallery=loaded;photoStatus="${loaded.size} shared photo(s)";busy=false}
          }catch(error:Exception){activity.runOnUiThread{photoStatus="Gallery load failed: ${error.message}";busy=false}}
         }
        },modifier=Modifier.fillMaxWidth()){Text("REFRESH SHARED GALLERY")}
        if(photoGallery.isEmpty())Text("No shared photos yet. Send the first one.",color=Muted)
        photoGallery.forEach{photo->
         Text("From ${photo.optString("sender_username")} • ${photo.optString("created_at")}",color=Gold,fontSize=11.sp)
         AndroidView(
          factory={ctx->ImageView(ctx).apply{adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER}},
          update={view->
           try{view.setImageBitmap(BitmapFactory.decodeByteArray(Base64.decode(photo.optString("image_base64"),Base64.DEFAULT),0,Base64.decode(photo.optString("image_base64"),Base64.DEFAULT).size))}
           catch(_:Exception){view.setImageDrawable(null)}
          },
          modifier=Modifier.fillMaxWidth().height(220.dp)
         )
        }
        Text("Shared photos are visible to both paired accounts. Keep images under 5 MB.",color=Muted,fontSize=11.sp)
       }
       "Two-Way Voice Call"->{
        Text("Audio calls require both paired devices online and microphone permission.",color=Muted)
        Text(callStatus,color=Gold)
        if(incomingCall && !incomingVideoCall) {
         Text("INCOMING CALL — accept only if you recognize the caller.",color=White,fontWeight=FontWeight.Bold)
         Button(enabled=token.isNotBlank(),onClick={
          callAction="accept"
          microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
         },modifier=Modifier.fillMaxWidth()){Text("ACCEPT CALL")}
         Button(onClick={callCoordinator::rejectIncoming},modifier=Modifier.fillMaxWidth()){Text("REJECT CALL")}
        }
        Button(enabled=token.isNotBlank(),onClick={
         callAction="call"
         microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        },modifier=Modifier.fillMaxWidth()){Text("CALL PAIRED DEVICE")}
        Button(onClick={callCoordinator::endCall},modifier=Modifier.fillMaxWidth()){Text("END CALL")}
        Text("Microphone is used only after Android permission and a call action. Reliable cross-network calls still require TURN configuration.",color=Muted,fontSize=11.sp)
       }
       "Live Camera & Video Call"->{
        Text("This is a two-way video call: after both users accept and grant camera and microphone permissions, both cameras and microphones are active until the call ends.",color=Muted)
        Button(onClick={incomingConsent=!incomingConsent},modifier=Modifier.fillMaxWidth()){Text(if(incomingConsent)"Revoke local video approval" else "Allow this device to send camera video")}
        Text(if(incomingConsent)"This device may send camera video in the next call after Android permission is granted." else "This device camera remains disabled until you approve it.",color=Gold)
        if(incomingCall && incomingVideoCall){
         Text("INCOMING VIDEO CALL — camera will start only after you accept.",color=White,fontWeight=FontWeight.Bold)
         Button(enabled=incomingConsent&&token.isNotBlank(),onClick={callAction="video_accept";cameraPermission.launch(Manifest.permission.CAMERA)},modifier=Modifier.fillMaxWidth()){Text("ACCEPT VIDEO CALL")}
         Button(onClick={callCoordinator::rejectIncoming},modifier=Modifier.fillMaxWidth()){Text("REJECT VIDEO CALL")}
        }
        Button(enabled=token.isNotBlank()&&incomingConsent,onClick={callAction="video_call";cameraPermission.launch(Manifest.permission.CAMERA)},modifier=Modifier.fillMaxWidth()){Text("START VIDEO CALL")}
        Button(onClick={callCoordinator::endCall},modifier=Modifier.fillMaxWidth()){Text("END VIDEO CALL")}
        AndroidView(
         factory={ctx->SurfaceViewRenderer(ctx).also{renderer->
          remoteVideoRenderer=renderer
          callCoordinator.attachRemoteRenderer(renderer)
         }},
         modifier=Modifier.fillMaxWidth().height(240.dp)
        )
        Text("Remote video appears here after the other device accepts and a media connection is established. TURN is still required for reliable mobile-network connectivity.",color=Muted,fontSize=11.sp)
       }
       "Privacy & Consent"->Text("Location, microphone and camera must be enabled only while the user is present and consents. Stop access by revoking permission in Android Settings.",color=Muted)
      }
     }
     Spacer(Modifier.height(18.dp))
     Button(onClick={page="Home"},modifier=Modifier.fillMaxWidth()){Text("Back to Home")}
    }
   }
  }
 }
}
@Composable private fun PanelBox(content:@Composable ColumnScope.()->Unit){
 Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=Panel),elevation=CardDefaults.cardElevation(defaultElevation=5.dp),border=androidx.compose.foundation.BorderStroke(1.dp,Gold.copy(alpha=.28f))){
  Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
 }
}
@Composable private fun Feature(title:String,onClick:()->Unit){
 Surface(onClick=onClick,modifier=Modifier.fillMaxWidth().padding(vertical=5.dp),shape=RoundedCornerShape(18.dp),color=Color(0xFF15130F),border=androidx.compose.foundation.BorderStroke(1.dp,Gold.copy(alpha=.22f)),shadowElevation=2.dp){
  Row(Modifier.padding(horizontal=18.dp,vertical=18.dp),verticalAlignment=Alignment.CenterVertically){
   Box(Modifier.size(38.dp).background(Gold.copy(alpha=.12f),RoundedCornerShape(12.dp)),contentAlignment=Alignment.Center){Text("✦",color=Gold,fontSize=18.sp)}
   Spacer(Modifier.width(14.dp));Text(title,color=White,fontSize=15.sp,fontWeight=FontWeight.SemiBold);Spacer(Modifier.weight(1f));Text("›",color=Gold,fontSize=26.sp)
  }
 }
}
private fun photoBytes(activity:FragmentActivity, uri:Uri):ByteArray{
 return activity.contentResolver.openInputStream(uri)?.use{it.readBytes()}
  ?: throw IllegalStateException("Cannot read selected photo")
}

private fun auth(action:String,user:String,pass:String):String{
 require(user.length>=3){"Username must be at least 3 characters"};require(pass.length>=8){"Password must be at least 8 characters"}
 val body=JSONObject().put("username",user).put("password",pass)
 val c=URL("$API/auth/$action").openConnection() as HttpURLConnection
 c.requestMethod="POST";c.connectTimeout=20000;c.readTimeout=30000;c.doOutput=true;c.setRequestProperty("Content-Type","application/json")
 OutputStreamWriter(c.outputStream).use{it.write(body.toString())}
 val stream=if(c.responseCode<400)c.inputStream else c.errorStream
 val response=stream.bufferedReader().use{it.readText()}
 if(c.responseCode>=400)throw IllegalStateException(JSONObject(response).optString("detail","Request failed"))
 return if(action=="register")"Account created. Now tap Login." else "Signed in"
}
private fun login(user:String,pass:String):String{
 require(user.length>=3){"Enter username"};require(pass.length>=8){"Enter password"}
 val body=JSONObject().put("username",user).put("password",pass)
 val c=URL("$API/auth/login").openConnection() as HttpURLConnection
 c.requestMethod="POST";c.connectTimeout=20000;c.readTimeout=30000;c.doOutput=true;c.setRequestProperty("Content-Type","application/json")
 OutputStreamWriter(c.outputStream).use{it.write(body.toString())}
 val stream=if(c.responseCode<400)c.inputStream else c.errorStream
 val response=stream.bufferedReader().use{it.readText()}
 if(c.responseCode>=400)throw IllegalStateException(JSONObject(response).optString("detail","Login failed"))
 return JSONObject(response).getString("access_token")
}

private fun authorizedRequest(method:String,path:String,token:String,body:JSONObject?):JSONObject{
 val c=URL("$API$path").openConnection() as HttpURLConnection
 c.requestMethod=method;c.connectTimeout=20000;c.readTimeout=30000
 c.setRequestProperty("Authorization","Bearer $token")
 if(body!=null){c.doOutput=true;c.setRequestProperty("Content-Type","application/json");OutputStreamWriter(c.outputStream).use{it.write(body.toString())}}
 val stream=if(c.responseCode<400)c.inputStream else c.errorStream
 val response=stream.bufferedReader().use{it.readText()}
 if(c.responseCode>=400)throw IllegalStateException(JSONObject(response).optString("detail","Request failed"))
 return JSONObject(response)
}
