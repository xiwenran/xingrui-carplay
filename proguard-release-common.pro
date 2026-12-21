# =====================================================================
# 星瑞 CarPlay App 级 R8 深度混淆唯一真源（由 :automotive 与 :mobile 共同引入）
# =====================================================================

# 1) 深度结构扁平化与元信息剥离：
#    - 所有业务类重打包进单一短包名 x.*，隐藏 xingrui/vhal/climate/audio/trip/dvr 架构层级
#    - 抹除原始 .kt 源文件名与局部变量调试表，显著增加反编译阅读成本
-repackageclasses 'x'
-allowaccessmodification
-renamesourcefileattribute SourceFile
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
