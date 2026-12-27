#include "feelime.h"
#undef NDEBUG
#include <assert.h>
#include <stdio.h>
#include <string.h>

int main(void) {
    const char *table = "ni\tni\t-\nhao\thao\t-\nhk\thao\t-\n";
    FILE *f = fopen("words.tsv","wb");
    assert(f);
    fputs("---\nname: test\n...\n你\tni\t50\n好\thao\t50\n你好\tni hao\t500\n", f);
    for (int i=0;i<80;i++) fprintf(f,"字%d\tni\t1\n",i);
    fclose(f);
    fe_source source = {"words.tsv",0,1,2};
    assert(fe_compile(&source,1,table,strlen(table),"test.fpy"));
    f = fopen("test.fpy","rb");
    assert(f);
    char data[8192];
    size_t size = fread(data,1,sizeof data,f);
    fclose(f);
    assert(!fe_open(data,7,NULL,0,0));
    assert(!fe_validate(data,size-1));
    fe_candidate c;
    for (int i=0;i<2;i++) {
        fe_session *s = fe_open(data,size,table,strlen(table),i ? FE_T9 : 0);
        assert(s);
        assert(fe_query(s,"'",1)<0);
        assert(fe_query(s,NULL,0)==0);
        assert(fe_query(s,"ni",2)>0);
        assert(fe_next(s)>0);
        assert(fe_query(s,i ? "64426":"nihao",5)>0);
        assert(fe_get(s,0,&c) && c.consumed==5 && c.bytes==strlen("你好"));
        assert(!memcmp(c.text,"你好",c.bytes));
        assert(!fe_get(s,9999,&c));
        assert(fe_query(s,"ni'hk",5)>0 && fe_get(s,0,&c) && c.consumed==5);
        fe_close(s);
    }
    fe_close(NULL);
    remove("test.fpy");
    remove("words.tsv");
}
