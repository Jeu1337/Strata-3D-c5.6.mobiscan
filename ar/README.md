# Free measuring (ARCore)

An optional extra for your own phone: point the phone at two places and read the distance between them, without a card
in the picture. It is rough. For sizes a part has to fit, use the photo with a bank card or a caliper.

It uses Google's ARCore library, which is not open source ("ARCore Additional Terms of Service"). Strata:3D is under the
GNU AGPL, so **an app built with this module must not be passed on to others**. The normal build doesn't contain it and
needs nothing from here.

Build it for yourself:

```
./gradlew assembleDebug -Pstrata.withAr=true
```

The phone needs [Google Play Services for AR](https://play.google.com/store/apps/details?id=com.google.ar.core); the app
offers to install it. In the app, tap **Measure with the camera**, then **Without a card**.
