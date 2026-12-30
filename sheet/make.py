import xlsxwriter, random, datetime as D
OUT="MultiFace-Progress.xlsx"; M=40
SITES=["Facebook","YouTube","TikTok"]; COL=["#2f6fd6","#e0536a","#14938a"]
INK,SOFT,LINE,PAGE,VIO,LILAC="#14162a","#565a70","#e2e4ec","#f5f6f8","#4b32c9","#e4deff"
GOOD,GOODB,BAD,BADB,WARN,WARNB="#17663f","#dff3e7","#a32020","#fde2e0","#7a4a00","#ffe9cf"
w=xlsxwriter.Workbook(OUT); w.formats[0].set_font_name("Arial"); w.formats[0].set_font_size(10)
def F(**k): return w.add_format({"font_name":"Arial","font_size":10,"font_color":INK,"valign":"vcenter",**k})
T=F(font_size=20,bold=1); SUB=F(font_color=SOFT); H2=F(font_size=13,bold=1)
HD=F(bold=1,font_color=SOFT,bottom=1,bottom_color=LINE,text_wrap=1); HR=F(bold=1,font_color=SOFT,bottom=1,bottom_color=LINE,align="right",text_wrap=1)
R=dict(bottom=1,bottom_color=LINE); C=F(**R); CB=F(bold=1,**R); NUM=F(num_format="#,##0;-#,##0;-",**R); NB=F(num_format="#,##0",bold=1,**R); PCT=F(num_format="0%",**R); DAY=F(num_format="ddd d mmm",align="left",**R); DATE=F(num_format="d mmm yyyy",align="left",**R); MON=F(num_format="mmmm yyyy",align="left",bold=1,**R); RT=F(align="right",**R); CHG=F(num_format="+0%;-0%;0%",**R)
INP=F(font_color="#0000ff",bg_color="#fff8d6",**R); INPD=F(font_color="#0000ff",bg_color="#fff8d6",num_format="d mmm yyyy",align="left",**R); LINK=F(font_color=VIO,underline=1,**R)
fg=w.add_format(dict(font_color=GOOD,bg_color=GOODB)); fb=w.add_format(dict(font_color=BAD,bg_color=BADB,bold=1)); fw=w.add_format(dict(font_color=WARN,bg_color=WARNB,bold=1)); F0=w.add_format(dict(font_color=SOFT,bg_color="#eceef4"))
S={n:w.add_worksheet(n) for n in("Dashboard","Daily","Weekly","Monthly","Links","Creators","Plan","Numbers")}
for n,s in S.items(): s.hide_gridlines(2); s.set_landscape(); s.set_paper(9); s.set_margins(.4,.4,.4,.4); s.set_tab_color({"Dashboard":VIO,"Links":COL[2],"Creators":COL[2],"Numbers":"#b9bcc9","Plan":"#b9bcc9"}.get(n,COL[0]))
O0,O1=6,5+M; off=lambda c:f"Creators!${c}${O0}:${c}${O1}"
L=lambda c:f"Links!${c}:${c}"
P=lambda c:f"Plan!${c}:${c}"
fv=w.add_format(dict(font_color="#2a1a7c",bg_color=LILAC))
def words(s,cells):
    for x,f in(("Complete",fg),("In progress",fv),("Stopped",fb)): s.conditional_format(cells,{"type":"cell","criteria":"==","value":f'"{x}"',"format":f})
# --- Links
s=S["Links"]; s.freeze_panes(1,0)
for c,(h,wd) in enumerate((("Date",14),("Time",8),("Creator",18),("Site",11),("Kind",10),("Title",32),("Link",42),("Status",11),("Confirmed at",17),("Note",34))): s.set_column(c,c,wd); s.write(0,c,h,HD)
HI=F(bold=1,font_color=SOFT,bottom=1,bottom_color=LINE,indent=1); CI=F(indent=1,**R); DAYI=F(num_format="ddd d mmm",align="left",indent=1,**R)
for c in range(10): s.set_column(c,c,(16,8,20,11,10,34,46,12,17,40)[c],F(num_format="ddd d mmm yyyy",align="left") if c==0 else F(bold=1) if c==2 else F(font_color=VIO) if c==6 else F())
s.write(0,10,"Id",HD); s.write(0,11,"Look",HD); s.set_column(10,11,12,F(),{"hidden":True}); N=20001
OTHER=("Draft","Private","Unlisted","Scheduled","Blocked","Not found")
def marks(s,*at):
    for x,f in(("Confirmed",fg),("Checking",fv),("Needs you",fw),("Waiting",F0)): s.conditional_format(*at,{"type":"cell","criteria":"==","value":f'"{x}"',"format":f})
marks(s,1,7,N-1,7)
# --- Creators
s=S["Creators"]; s.set_column(0,0,22); s.set_column(1,1,14); s.set_column(2,12,11.5); s.set_column(13,13,10,F(),{"hidden":True}); s.set_row(0,32); s.write(0,0,"Creators",T); s.write(1,0,"The app fills this in. Nothing has to be written here.",SUB); s.write(3,2,"Planned today",F(bold=1,font_color=SOFT,bottom=1,bottom_color=LINE)); s.write(3,3,"",HD); s.write(3,4,"",HD)
for c,h in enumerate(("Creator","First day","Facebook","YouTube","TikTok","In all","Done today","This week","This month","Planned this month","Done this month","Last post","State","Id")): s.write(4,c,h,HD if c<2 else HI if c>10 else HR)
s.set_row(4,30); T0="Dashboard!$K$2"; MO=f"DATE(YEAR({T0}),MONTH({T0}),1)"
for r in range(O0,O1+1):
    no=lambda f:f'=IF($A{r}="","",{f})'
    s.write_blank(r-1,0,None,CB); s.write_blank(r-1,1,None,DATE)
    for c in range(3): s.write_formula(r-1,2+c,no(f'SUMIFS({P("CDE"[c])},{P("A")},{T0},{P("B")},$A{r})'),NUM)
    s.write_formula(r-1,5,no(f"SUM(C{r}:E{r})"),NUM); cnt=lambda frm:no(f'COUNTIFS({L("C")},$A{r},{L("H")},"Confirmed",{L("A")},">="&{frm})')
    s.write_formula(r-1,6,cnt(T0),NUM); s.write_formula(r-1,7,cnt(f"({T0}-WEEKDAY({T0},2)+1)"),NUM); s.write_formula(r-1,8,cnt(MO),NUM)
    s.write_formula(r-1,9,no("+".join(f'SUMIFS({P(c)},{P("A")},">="&{MO},{P("B")},$A{r})' for c in "CDE")),NUM); s.write_formula(r-1,10,no(f"IF(J{r}=0,0,MIN(1,I{r}/J{r}))"),PCT)
    s.write_formula(r-1,11,no(f'IF(COUNTIFS({L("C")},$A{r},{L("H")},"Confirmed")=0,"",_xlfn.MAXIFS({L("A")},{L("C")},$A{r},{L("H")},"Confirmed"))'),DAYI)
    s.write_formula(r-1,12,no("IF("+"+".join(f'AND({c}{r}>0,SUMIFS({P(c)},{P("A")},{T0}-1,{P("B")},$A{r})>0,COUNTIFS({L("C")},$A{r},{L("D")},"{x}",{L("H")},"Confirmed",{L("A")},">"&{T0}-2)=0)*1' for c,x in zip("CDE",SITES))+f'>0,"Stopped",IF(F{r}=0,"No plan",IF(G{r}>=F{r},"Complete","In progress")))'),CI)
words(s,f"M{O0}:M{O1}"); s.write(O1+1,0,"Stopped: one of its sites had no post yesterday and none today.",SUB)
s=S["Plan"]; s.freeze_panes(1,0)
for c,h in enumerate(("Date","Creator",*SITES)): s.set_column(c,c,(16,22,11,11,11)[c],F(num_format="ddd d mmm yyyy",align="left") if c==0 else F()); s.write(0,c,h,HD)
# --- Numbers
s=S["Numbers"]; days=190; s.set_column(0,8,12); s.write(0,0,"One row a day, for the charts. Nobody needs to touch this.",SUB)
for c,h in enumerate(("Date","Facebook","YouTube","TikTok","Confirmed","Planned","Week of","Month")): s.write(2,c,h,HD if c in(0,6,7) else HR)
SEL='IF(Dashboard!$C$4="All creators","*",Dashboard!$C$4)'; s.write(0,8,"Shown creator",SUB); s.write_formula(0,9,"="+SEL,C)
for i in range(days):
    r=4+i; s.write_formula(r-1,0,f"={T0}-{i}",DATE)
    for c,x in enumerate(SITES): s.write_formula(r-1,1+c,f'=COUNTIFS({L("A")},$A{r},{L("C")},$J$1,{L("D")},"{x}",{L("H")},"Confirmed")',NUM)
    s.write_formula(r-1,4,f"=SUM(B{r}:D{r})",NB); s.write_formula(r-1,5,"="+"+".join(f'SUMIFS({P(c)},{P("A")},$A{r},{P("B")},$J$1)' for c in "CDE"),NUM); s.write_formula(r-1,6,f"=A{r}-WEEKDAY(A{r},2)+1",DATE); s.write_formula(r-1,7,f"=DATE(YEAR(A{r}),MONTH(A{r}),1)",DATE)
X=lambda c:f"Numbers!${c}$4:${c}${3+days}"
shown='="Shown: "&Dashboard!$C$4&". Change it on the Dashboard."'
def head(s,t,sub,wd=(16,11,11,11,11,11,11,13)):
    for c,x in enumerate(wd): s.set_column(c,c,x)
    s.set_row(0,32); s.write(0,0,t,T); s.write(1,0,sub,SUB)
def pct(s,rng): s.conditional_format(rng,{"type":"cell","criteria":">=","value":.95,"format":fg}); s.conditional_format(rng,{"type":"cell","criteria":"<","value":.9,"format":fw})
AX=dict(name="Arial",size=9,color=SOFT)
def chart(kind,title,sub=None,legend=True,size=(560,280)):
    c=w.add_chart({"type":kind,**({"subtype":sub} if sub else {})}); c.set_title({"name":title,"name_font":dict(name="Arial",size=12,color=INK,bold=True),"overlay":False}); c.set_legend({"position":"bottom","font":AX} if legend else {"none":True}); c.set_size(dict(width=size[0],height=size[1])); c.set_chartarea(dict(border=dict(color=LINE),fill=dict(color="#ffffff"))); c.set_plotarea(dict(fill=dict(color="#ffffff")))
    c.set_y_axis(dict(num_font=AX,major_gridlines=dict(visible=True,line=dict(color="#eceef3",width=.75)),line=dict(none=True),min=0)); c.set_x_axis(dict(num_font=AX,line=dict(color="#c9ccd8"),major_tick_mark="none")); return c
def stacked(sheet,a,b,cat,cols,title,fmt,size=(560,280),rev=False):
    c=chart("column",title,"stacked",True,size)
    for k,(x,hx) in enumerate(zip(cols,COL)): c.add_series(dict(name=SITES[k],categories=f"={sheet}!${cat}${a}:${cat}${b}",values=f"={sheet}!${x}${a}:${x}${b}",fill=dict(color=hx),border=dict(color="#ffffff",width=1),gap=45))
    c.set_x_axis(dict(num_font=AX,line=dict(color="#c9ccd8"),major_tick_mark="none",num_format=fmt,text_axis=True,reverse=False)); return c
# --- Daily
s=S["Daily"]; head(s,"Daily","Double press the yellow cell and choose a day. For today again, write =TODAY() there.",(20,14,14,14,12,13,3,14,10,10,10,10,10,10)); s.write(2,0,"Day",CB); s.write_formula(2,1,"=TODAY()",INPD); s.data_validation("B3",{"validate":"date","criteria":">","value":D.date(2020,1,1),"ignore_blank":True})
for c,h in enumerate(("Creator","Facebook","YouTube","TikTok","In all","State")): s.write(4,c,h,HI if c==5 else HD if c==0 else HR)
s.write(5,0,"All creators",CB); s.write(5,5,"",C)
for c,(x,pc) in enumerate(zip(SITES,"CDE")): s.write_formula(5,1+c,f'=COUNTIFS({L("A")},$B$3,{L("D")},"{x}",{L("H")},"Confirmed")&" of "&SUMIFS({P(pc)},{P("A")},$B$3)',F(bold=1,align="right",**R))
s.write_formula(5,4,f"=SUM(E7:E{6+M})",NB)
for i in range(M):
    r=7+i; o=O0+i; s.write_formula(r-1,0,f'=IF(Creators!A{o}="","",Creators!A{o})',CB); pl=lambda pc:f'SUMIFS({P(pc)},{P("A")},$B$3,{P("B")},$A{r})'; all_="("+"+".join(pl(c) for c in "CDE")+")"
    for c,(x,pc) in enumerate(zip(SITES,"CDE")):
        k=f'COUNTIFS({L("A")},$B$3,{L("C")},$A{r},{L("D")},"{x}",{L("H")},"Confirmed")'; s.write_formula(r-1,1+c,f'=IF($A{r}="","",IF(AND({pl(pc)}=0,{k}=0),"-",{k}&" of "&{pl(pc)}))',RT)
    s.write_formula(r-1,4,f'=IF($A{r}="","",COUNTIFS({L("A")},$B$3,{L("C")},$A{r},{L("H")},"Confirmed"))',NB)
    s.write_formula(r-1,5,f'=IF($A{r}="","",IF({all_}=0,"No plan",IF(E{r}>={all_},"Complete",IF($B$3={T0},"In progress",({all_}-E{r})&" missing"))))',CI)
e=6+M
less=lambda c:f'=AND($B$3<TODAY(),ISNUMBER(FIND(" of ",{c})),IFERROR(VALUE(LEFT({c},FIND(" of ",{c})-1))<VALUE(MID({c},FIND(" of ",{c})+4,9)),FALSE))'
zero=lambda c:f'=IFERROR(AND($B$3<TODAY(),LEFT({c},5)="0 of ",MID({c},6,9)<>"0"),FALSE)'
s.conditional_format(f"B6:D{e}",{"type":"formula","criteria":zero("B6"),"format":fb,"stop_if_true":True}); s.conditional_format(f"B6:D{e}",{"type":"formula","criteria":less("B6"),"format":fw})
words(s,f"F6:F{e}"); s.conditional_format(f"F6:F{e}",{"type":"text","criteria":"containing","value":"missing","format":fw})
s.write(2,7,"The last 30 days",H2)
for c,h in enumerate(("Day","Facebook","YouTube","TikTok","Confirmed","Planned","Done")): s.write(4,7+c,h,HD if c==0 else HR)
for i in range(30):
    r=6+i
    for c,(x,f) in enumerate(zip("ABCDEF",(DAY,NUM,NUM,NUM,NB,NUM))): s.write_formula(r-1,7+c,f"=Numbers!{x}{4+i}",f)
    s.write_formula(r-1,13,f"=IF(M{r}=0,0,L{r}/M{r})",PCT)
pct(s,"N6:N35"); s.write_formula(3,7,shown,SUB)
# --- Weekly, Monthly
def table(s,n,first,step,key,fmt,label,extra):
    for c,h in enumerate((label,)+tuple(SITES)+("Confirmed","Planned","Done","Change")): s.write(4,c,h,HD if c==0 else HR)
    for i in range(n):
        r=6+i; s.write_formula(r-1,0,first if i==0 else step.format(p=r-1),fmt)
        for c,x in enumerate("BCD"): s.write_formula(r-1,1+c,f"=SUMIFS({X(x)},{X(key)},$A{r})",NUM)
        s.write_formula(r-1,4,f"=SUM(B{r}:D{r})",NB); s.write_formula(r-1,5,f"=SUMIFS({X('F')},{X(key)},$A{r})",NUM); s.write_formula(r-1,6,f"=IF(F{r}=0,0,E{r}/F{r})",PCT)
        if i==n-1 or i==0: s.write(r-1,7,extra if i==0 else "",F(font_color=SOFT,align="right",**R))
        else: s.write_formula(r-1,7,f'=IF(E{r+1}=0,"",E{r}/E{r+1}-1)',CHG)
    pct(s,f"G6:G{5+n}"); s.write_formula(6+n,0,shown,SUB)
s=S["Weekly"]; head(s,"Weekly","Monday to Sunday. The newest week stands first and counts up to today."); table(s,12,f"={T0}-WEEKDAY({T0},2)+1","=A{p}-7","G",F(num_format='"Week of" d mmm',align="left",bold=1,**R),"Week","still running")
s.set_column(0,0,18)
s=S["Monthly"]; head(s,"Monthly","The newest month stands first and counts up to today."); table(s,6,f"=DATE(YEAR({T0}),MONTH({T0}),1)","=DATE(YEAR(A{p}),MONTH(A{p})-1,1)","H",MON,"Month","still running"); s.set_column(0,0,18)
s.write(15,0,"Every creator, month by month",H2); s.write(16,0,"Creator",HD)
for m in range(6): s.write_formula(16,1+m,f"=A{11-m}",F(num_format="mmm yyyy",bold=1,font_color=SOFT,align="right",bottom=1,bottom_color=LINE))
for i in range(M):
    r=18+i; s.write_formula(r-1,0,f'=IF(Creators!A{O0+i}="","",Creators!A{O0+i})',CB)
    for m in range(6): k="BCDEFG"[m]; s.write_formula(r-1,1+m,f'=IF($A{r}="","",COUNTIFS({L("C")},$A{r},{L("H")},"Confirmed",{L("A")},">="&{k}$17,{L("A")},"<"&DATE(YEAR({k}$17),MONTH({k}$17)+1,1)))',NUM)
s.conditional_format(f"B18:G{17+M}",{"type":"2_color_scale","min_color":"#ffffff","max_color":"#b9aef0"})
# helper of charts: oldest first, on Numbers
s=S["Numbers"]; s.write(2,10,"Day",HD); [s.write(2,11+c,h,HR) for c,h in enumerate(SITES)]
for i in range(14):
    r=4+i; s.write_formula(r-1,10,f"=A{17-i}",F(num_format="d mmm",**R)); [s.write_formula(r-1,11+c,f"={x}{17-i}",NUM) for c,x in enumerate("BCD")]
s.write(20,10,"Week",HD); [s.write(20,11+c,h,HR) for c,h in enumerate((*SITES,"Confirmed","Planned"))]
for i in range(12):
    r=22+i; s.write_formula(r-1,10,f"=Weekly!A{17-i}",F(num_format="d mmm",**R)); [s.write_formula(r-1,11+c,f"=Weekly!{x}{17-i}",NUM) for c,x in enumerate("BCDEF")]
s.write(36,10,"Month",HD); [s.write(36,11+c,h,HR) for c,h in enumerate((*SITES,"Confirmed","Planned"))]
for i in range(6):
    r=38+i; s.write_formula(r-1,10,f"=Monthly!A{11-i}",F(num_format="mmm",**R)); [s.write_formula(r-1,11+c,f"=Monthly!{x}{11-i}",NUM) for c,x in enumerate("BCDEF")]
def lines(a,b,title,fmt,size):
    c=chart("line",title,None,True,size)
    c.add_series(dict(name="Confirmed",categories=f"=Numbers!$K${a}:$K${b}",values=f"=Numbers!$O${a}:$O${b}",line=dict(color=VIO,width=2.25),marker=dict(type="circle",size=7,fill=dict(color=VIO),border=dict(color="#ffffff"))))
    c.add_series(dict(name="Planned",categories=f"=Numbers!$K${a}:$K${b}",values=f"=Numbers!$P${a}:$P${b}",line=dict(color="#8b8fa3",width=1.5,dash_type="dash")))
    c.set_x_axis(dict(num_font=AX,line=dict(color="#c9ccd8"),major_tick_mark="none",num_format=fmt,text_axis=True)); return c
S["Weekly"].insert_chart("J3",stacked("Numbers",22,33,"K","LMN","Confirmed posts per week",'d mmm',(620,300))); S["Weekly"].insert_chart("J19",lines(22,32,"Confirmed and planned, full weeks",'d mmm',(620,280)))
S["Monthly"].insert_chart("J3",stacked("Numbers",38,43,"K","LMN","Confirmed posts per month",'mmm',(620,300))); S["Monthly"].insert_chart("J19",lines(38,43,"Confirmed and planned",'mmm',(620,280)))
# --- Dashboard
s=S["Dashboard"]; s.set_column(0,0,2); s.set_column(1,12,11.5); s.set_column(13,13,2)
bg=F(bg_color=PAGE)
for r in range(0,53+M): s.set_row(r,18,bg)
s.set_row(0,34,bg); g=lambda **k:F(bg_color=PAGE,**k)
s.merge_range("B1:H1","MultiFace progress",g(font_size=20,bold=1)); s.merge_range("I1:M1","",g(bold=1,font_color=WARN,align="right"))
s.merge_range("B2:I2","Every post of every creator, filled in by the MultiFace app",g(font_color=SOFT)); s.write("J2","Today",g(font_color=SOFT,align="right")); s.merge_range("K2:M2","",g()); s.write_formula("K2","=TODAY()",g(num_format="dddd, d mmmm yyyy",bold=1,align="right"))
s.set_row(3,24,bg); s.write("B4","Show",g(bold=1)); s.merge_range("C4:E4","All creators",F(bg_color="#fff8d6",font_color="#0000ff",bold=1,border=1,border_color=LINE)); s.merge_range("F4:M4","  Choose one creator here and all numbers and charts change",g(font_color=SOFT))
S["Numbers"].write(20,17,"Choices",HD); S["Numbers"].write(21,17,"All creators",C)
for i in range(M): S["Numbers"].write_formula(22+i,17,f'=IF(Creators!A{O0+i}="","",Creators!A{O0+i})',C)
s.data_validation("C4",{"validate":"list","source":f"=Numbers!$R$22:$R${22+M}"})
W="#ffffff"
def tile(c0,c1,label,big,under,color=INK):
    a,b=c0,c1; s.merge_range(f"{a}6:{b}6",label,F(bg_color=W,font_color=SOFT,bold=1,indent=1,top=1,left=1,right=1,top_color=LINE,left_color=LINE,right_color=LINE)); s.merge_range(f"{a}7:{b}7","",F(bg_color=W)); s.write_formula(f"{a}7",big,F(bg_color=W,font_size=26,bold=1,font_color=color,indent=1,align="left",num_format="#,##0",left=1,right=1,left_color=LINE,right_color=LINE))
    f=F(bg_color=W,font_color=SOFT,indent=1,bottom=1,left=1,right=1,bottom_color=LINE,left_color=LINE,right_color=LINE); s.merge_range(f"{a}8:{b}8","",f); s.write_formula(f"{a}8",under,f)
s.set_row(5,22,bg); s.set_row(6,38,bg); s.set_row(7,22,bg)
un=lambda p,q:f'="of "&TEXT({p},"#,##0")&" planned, "&TEXT(IF({p}=0,0,{q}/{p}),"0%")'
tile("B","D","Confirmed today","=Numbers!E4",un("Numbers!F4","Numbers!E4")); tile("E","G","This week","=Weekly!E6",un("Weekly!F6","Weekly!E6").replace("planned","planned so far")); tile("H","J","This month","=Monthly!E6",un("Monthly!F6","Monthly!E6").replace("planned","planned so far"))
tile("K","M","Needs you",f'=COUNTIFS({L("A")},">"&K2-7,{L("C")},Numbers!J1,{L("H")},"Needs you")','="wait for a word of yours, 7 days"',WARN)
SZ=(506,288)
s.insert_chart("B10",stacked("Numbers",4,17,"K","LMN","Daily: the last 14 days",'d mmm',SZ),dict(x_offset=0)); s.insert_chart("H10",lines(22,32,"Weekly: confirmed and planned, full weeks",'d mmm',SZ),dict(x_offset=6))
s.insert_chart("B23",stacked("Numbers",38,43,"K","LMN","Monthly: confirmed posts per month",'mmm',SZ))
c=chart("bar","Creators: how much of this month's plan is done",None,False,SZ); c.add_series(dict(name="Done",categories=f"=Creators!$A${O0}:$A${O1}",values=f"=Creators!$K${O0}:$K${O1}",fill=dict(color=VIO),gap=55,data_labels=dict(value=True,num_format="0%",font=dict(name="Arial",size=9,color=INK)))); c.set_x_axis(dict(visible=False,min=0,max=1.1,major_gridlines=dict(visible=False))); c.set_y_axis(dict(reverse=True,num_font=dict(name="Arial",size=9,color=INK),line=dict(none=True),major_tick_mark="none",major_gridlines=dict(visible=False))); s.insert_chart("H23",c,dict(x_offset=6))
s=S["Numbers"]; s.write(2,18,"Day",HD); [s.write(2,19+c,h,HR) for c,h in enumerate(("Confirmed","On the way","Needs you"))]
for i in range(14):
    r=4+i; s.write_formula(r-1,18,f"=A{17-i}",F(num_format="d mmm",**R)); s.write_formula(r-1,19,f"=E{17-i}",NUM)
    s.write_formula(r-1,20,f'=COUNTIFS({L("A")},$S{r},{L("C")},$J$1,{L("H")},"Checking")+COUNTIFS({L("A")},$S{r},{L("C")},$J$1,{L("H")},"Waiting")',NUM); s.write_formula(r-1,21,f'=COUNTIFS({L("A")},$S{r},{L("C")},$J$1,{L("H")},"Needs you")',NUM)
s.write(20,18,"Last 30 days",HD); s.write(20,19,"Posts",HR)
for i,x in enumerate(("Refused","Draft","Private","Not found","Blocked","Unlisted","Scheduled")):
    s.write(21+i,18,x,C); s.write_formula(21+i,19,f'=COUNTIFS({L("A")},">"&{T0}-30,{L("C")},$J$1,{L("H")},"Needs you",{L("J")},$S{22+i}&"*")',NUM)
s=S["Dashboard"]; c=chart("column","The last 14 days: what is confirmed, on the way, or needs you","stacked",True,SZ)
for x,hx,n in(("T",VIO,"Confirmed"),("U","#cfc7f7","On the way"),("V","#e08a1e","Needs you")): c.add_series(dict(name=n,categories="=Numbers!$S$4:$S$17",values=f"=Numbers!${x}$4:${x}$17",fill=dict(color=hx),border=dict(color="#ffffff",width=1),gap=45))
c.set_x_axis(dict(num_font=AX,line=dict(color="#c9ccd8"),major_tick_mark="none",num_format="d mmm",text_axis=True)); s.insert_chart("B36",c)
c=chart("bar","Why a post needed you: the last 30 days",None,False,SZ); c.add_series(dict(name="Posts",categories="=Numbers!$S$22:$S$28",values="=Numbers!$T$22:$T$28",fill=dict(color="#e08a1e"),gap=55,data_labels=dict(value=True,num_format="0;;",font=dict(name="Arial",size=9,color=INK)))); c.set_x_axis(dict(visible=False,min=0,major_gridlines=dict(visible=False))); c.set_y_axis(dict(reverse=True,num_font=dict(name="Arial",size=9,color=INK),line=dict(none=True),major_tick_mark="none",major_gridlines=dict(visible=False))); s.insert_chart("H36",c,dict(x_offset=6))
q=49; wf=lambda **k:F(bg_color=W,**R,**k); hh=lambda **k:F(bg_color=W,bold=1,font_color=SOFT,bottom=1,bottom_color=LINE,**k)
s.merge_range(q-1,1,q-1,6,"Today, creator by creator",g(font_size=13,bold=1)); s.merge_range(q-1,8,q-1,12,"What needs a look, all creators",g(font_size=13,bold=1))
s.merge_range(q,1,q,2,"Creator",hh()); [s.write(q,3+k,h,hh(align="right")) for k,h in enumerate(SITES)]; s.write(q,6,"State",hh(align="center"))
for i in range(M):
    r=q+1+i; o=O0+i; s.set_row(r,21,bg); s.merge_range(r,1,r,2,"",wf(bold=1)); s.write_formula(r,1,f'=IF(Creators!A{o}="","",Creators!A{o})',wf(bold=1))
    for k,(x,tc) in enumerate(zip(SITES,"CDE")): s.write_formula(r,3+k,f'=IF($B{r+1}="","",IF(Creators!{tc}{o}=0,"-",COUNTIFS({L("A")},$K$2,{L("C")},$B{r+1},{L("D")},"{x}",{L("H")},"Confirmed")&" of "&Creators!{tc}{o}))',wf(align="right"))
    s.write_formula(r,6,f"=Creators!M{o}",wf(align="center"))
    if i>7: continue
    big=f'LARGE({L("L")},{i+1})'; pick=lambda c:f'=IFERROR(IF({big}<$K$2-6,"",INDEX({L(c)},MATCH({big},{L("L")},0))),"")'
    s.merge_range(r,8,r,9,"",wf(bold=1)); s.write_formula(r,8,pick("C"),wf(bold=1)); s.write_formula(r,10,pick("D"),wf()); s.write_formula(r,11,pick("A"),wf(num_format="d mmm",align="right")); s.write_formula(r,12,pick("H"),wf(align="center"))
s.merge_range(q,8,q,9,"Creator",hh()); s.write(q,10,"Site",hh()); s.write(q,11,"Day",hh(align="right")); s.write(q,12,"State",hh(align="center"))
z=q+1+M; words(s,f"G{q+2}:G{z}")
marks(s,f"M{q+2}:M{q+9}")
s.set_portrait(); s.print_area(0,0,z+2,13); s.fit_to_pages(1,1)
for n in("Daily","Weekly","Monthly","Creators"): S[n].fit_to_pages(1,1)
S["Links"].fit_to_pages(1,0); S["Links"].print_area(0,0,40,9); S["Numbers"].fit_to_pages(1,0); S["Numbers"].print_area(0,0,45,21); s.activate(); w.close()
