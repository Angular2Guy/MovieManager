/**
 *    Copyright 2019 Sven Loesekann
   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at
       http://www.apache.org/licenses/LICENSE-2.0
   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
 */
import { TestBed, fakeAsync, tick } from "@angular/core/testing";
import { Router } from "@angular/router";
import { SplashComponent } from "./splash.component";

describe("SplashComponent", () => {
  let navigateByUrl: ReturnType<typeof vi.fn>;

  beforeEach(async () => {
    navigateByUrl = vi.fn().mockResolvedValue(true);
    await TestBed.configureTestingModule({
      imports: [SplashComponent],
      providers: [{ provide: Router, useValue: { navigateByUrl } }],
    }).compileComponents();
  });

  it("should create and navigate to search", fakeAsync(() => {
    const fixture = TestBed.createComponent(SplashComponent);
    fixture.detectChanges();
    tick();
    expect(fixture.componentInstance).toBeTruthy();
    expect(navigateByUrl).toHaveBeenCalledWith("search");
  }));

  it("should make the splash content visible after view init", fakeAsync(() => {
    const fixture = TestBed.createComponent(SplashComponent);
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector(".content").classList,
    ).not.toContain("splash-visible");
    tick();
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector(".content").classList,
    ).toContain("splash-visible");
  }));
});
